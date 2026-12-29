import fs from 'fs';
import path from 'path';
import { Router, Response } from 'express';
import { v4 as uuidv4 } from 'uuid';
import { SUBMISSION_STATUS, SubmissionStatus } from '@smsforwarder/shared';
import { JsonStore } from '../store/jsonStore';
import { AuthenticatedRequest, createDeviceOrAdminAuth } from '../middleware/auth';
import { InboxHub } from '../services/inboxHub';

const VALID_STATUSES = new Set<string>(Object.values(SUBMISSION_STATUS));

/**
 * Phone-facing Website Inbox API:
 *  - GET /inbox/submissions               (incremental sync with ?since=&limit=&status=)
 *  - GET /inbox/stream                    (real-time SSE stream for instant phone notifications)
 *  - GET /inbox/attachments/:attachmentId (authenticated private file/picture download)
 *  - PATCH /inbox/submissions/:id         (mark read/starred/status/notes)
 *  - DELETE /inbox/submissions/:id        (deletes submission + uploaded files)
 */
export function inboxRouter(
  store: JsonStore,
  hub: InboxHub,
  adminToken: string,
  toleranceMs: number,
  uploadsDir: string
): Router {
  const router = Router();
  const auth = createDeviceOrAdminAuth(store, adminToken, toleranceMs);

  router.use(auth);

  router.get('/submissions', (req: AuthenticatedRequest, res: Response) => {
    const since = String(req.query.since || '').trim();
    const status = String(req.query.status || '').trim().toUpperCase();
    const limit = Math.min(Math.max(Number(req.query.limit || 100), 1), 300);

    const deviceId = req.device?.device_id;
    const allowedChannelIds = deviceId
      ? new Set(
          store.snapshot.formChannels
            .filter((c) => !c.device_id || c.device_id === deviceId)
            .map((c) => c._id)
        )
      : null;

    let list = store.snapshot.formSubmissions;
    if (allowedChannelIds) {
      list = list.filter((s) => allowedChannelIds.has(s.channel_id));
    }
    if (since) {
      const sinceMs = Date.parse(since);
      if (Number.isFinite(sinceMs)) {
        list = list.filter((s) => Date.parse(s.updatedAt || s.createdAt) > sinceMs);
      }
    }
    if (status && VALID_STATUSES.has(status)) {
      list = list.filter((s) => s.status === status);
    }

    const unreadCount = list.filter((s) => !s.is_read).length;

    res.json({
      success: true,
      server_time: new Date().toISOString(),
      unread_count: unreadCount,
      submissions: list.slice(0, limit)
    });
  });

  router.get('/attachments/:attachmentId', (req: AuthenticatedRequest, res: Response) => {
    const attachmentId = String(req.params.attachmentId || '').trim();
    if (!attachmentId) {
      res.status(400).json({ success: false, message: 'Missing attachment id' });
      return;
    }

    const deviceId = req.device?.device_id;
    const allowedChannelIds = deviceId
      ? new Set(
          store.snapshot.formChannels
            .filter((c) => !c.device_id || c.device_id === deviceId)
            .map((c) => c._id)
        )
      : null;

    let foundAttachment: { name: string; mime_type: string; storage_name?: string } | undefined;
    for (const sub of store.snapshot.formSubmissions) {
      if (allowedChannelIds && !allowedChannelIds.has(sub.channel_id)) continue;
      const match = sub.attachments?.find((a) => a.id === attachmentId);
      if (match) {
        foundAttachment = match;
        break;
      }
    }

    if (!foundAttachment || !foundAttachment.storage_name) {
      res.status(404).json({ success: false, message: 'Attachment not found' });
      return;
    }

    const safeFileName = path.basename(foundAttachment.storage_name);
    const fullPath = path.resolve(uploadsDir, safeFileName);
    const resolvedRoot = path.resolve(uploadsDir);
    if (!fullPath.startsWith(resolvedRoot) || !fs.existsSync(fullPath)) {
      res.status(404).json({ success: false, message: 'Attachment file missing' });
      return;
    }

    res.setHeader('Content-Type', foundAttachment.mime_type || 'application/octet-stream');
    res.setHeader(
      'Content-Disposition',
      `inline; filename="${foundAttachment.name.replace(/"/g, '_')}"`
    );
    res.setHeader('X-Content-Type-Options', 'nosniff');
    res.sendFile(fullPath);
  });

  router.get('/stream', (req: AuthenticatedRequest, res: Response) => {
    res.setHeader('Content-Type', 'text/event-stream');
    res.setHeader('Cache-Control', 'no-cache, no-transform');
    res.setHeader('Connection', 'keep-alive');
    res.flushHeaders?.();

    const clientId = uuidv4();
    hub.addClient(clientId, res, req.device?.device_id);
    res.write(`event: connected\ndata: ${JSON.stringify({ time: new Date().toISOString() })}\n\n`);

    const keepAlive = setInterval(() => {
      try {
        res.write(`: ping ${Date.now()}\n\n`);
      } catch {
        clearInterval(keepAlive);
        hub.removeClient(clientId);
      }
    }, 25_000);

    req.on('close', () => {
      clearInterval(keepAlive);
      hub.removeClient(clientId);
    });
  });

  router.patch('/submissions/:id', (req: AuthenticatedRequest, res: Response) => {
    const id = req.params.id;
    const existing = store.snapshot.formSubmissions.find((s) => s._id === id);
    if (!existing) {
      res.status(404).json({ success: false, message: 'Submission not found' });
      return;
    }

    const body = (req.body || {}) as Record<string, unknown>;
    let updated = existing;

    store.update((draft) => {
      const target = draft.formSubmissions.find((s) => s._id === id);
      if (!target) return;
      if (typeof body.is_read === 'boolean') {
        target.is_read = body.is_read;
        if (body.is_read && target.status === SUBMISSION_STATUS.NEW) {
          target.status = SUBMISSION_STATUS.READ;
        }
      }
      if (typeof body.is_starred === 'boolean') {
        target.is_starred = body.is_starred;
      }
      if (typeof body.status === 'string' && VALID_STATUSES.has(body.status.toUpperCase())) {
        target.status = body.status.toUpperCase() as SubmissionStatus;
        if (target.status !== SUBMISSION_STATUS.NEW) {
          target.is_read = true;
        }
      }
      if (typeof body.notes === 'string') {
        target.notes = body.notes.trim().slice(0, 2000);
      }
      target.updatedAt = new Date().toISOString();
      updated = target;
    });

    res.json({ success: true, submission: updated });
  });

  router.delete('/submissions/:id', (req: AuthenticatedRequest, res: Response) => {
    const id = req.params.id;
    const target = store.snapshot.formSubmissions.find((s) => s._id === id);
    if (!target) {
      res.status(404).json({ success: false, message: 'Submission not found' });
      return;
    }

    // Delete any locally uploaded files associated with this submission
    if (target.attachments) {
      for (const att of target.attachments) {
        if (!att.storage_name) continue;
        try {
          const full = path.resolve(uploadsDir, path.basename(att.storage_name));
          if (full.startsWith(path.resolve(uploadsDir)) && fs.existsSync(full)) {
            fs.unlinkSync(full);
          }
        } catch {
          // ignore
        }
      }
    }

    store.update((draft) => {
      draft.formSubmissions = draft.formSubmissions.filter((s) => s._id !== id);
    });

    res.json({ success: true, deleted_id: id });
  });

  return router;
}
