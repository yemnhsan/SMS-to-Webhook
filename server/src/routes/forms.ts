import fs from 'fs';
import path from 'path';
import { Router, Request, Response, NextFunction } from 'express';
import multer from 'multer';
import { v4 as uuidv4 } from 'uuid';
import {
  FormAttachment,
  FormChannelRecord,
  FormSubmissionRecord,
  SUBMISSION_STATUS
} from '@smsforwarder/shared';
import { JsonStore } from '../store/jsonStore';
import { InboxHub } from '../services/inboxHub';
import { createRateLimiter } from '../middleware/security';

const MAX_FIELD_LEN = 4000;
const MAX_FIELDS = 50;
const MAX_FILES_PER_SUBMISSION = 5;
const MAX_FILE_SIZE_BYTES = 10 * 1024 * 1024; // 10 MB per file

const ALLOWED_MIME_TYPES = new Set([
  'image/jpeg',
  'image/png',
  'image/webp',
  'image/gif',
  'application/pdf',
  'text/plain',
  'text/csv',
  'application/msword',
  'application/vnd.openxmlformats-officedocument.wordprocessingml.document',
  'application/vnd.ms-excel',
  'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet',
  'application/zip'
]);

function sanitizeValue(val: unknown): string {
  if (val === null || val === undefined) return '';
  if (typeof val === 'string') return val.trim().slice(0, MAX_FIELD_LEN);
  if (typeof val === 'number' || typeof val === 'boolean') return String(val);
  try {
    return JSON.stringify(val).slice(0, MAX_FIELD_LEN);
  } catch {
    return '';
  }
}

function sanitizeFileName(raw: string): string {
  const base = path.basename(raw || 'file').replace(/[^a-zA-Z0-9._ -]/g, '_');
  return base.slice(0, 120) || 'attachment';
}

function pickFirst(fields: Record<string, string>, keys: string[]): string {
  const lowerMap = new Map<string, string>();
  for (const [k, v] of Object.entries(fields)) {
    lowerMap.set(k.toLowerCase().replace(/[^a-z0-9]/g, ''), v);
  }
  for (const key of keys) {
    const normalized = key.toLowerCase().replace(/[^a-z0-9]/g, '');
    const found = lowerMap.get(normalized);
    if (found && found.trim().length > 0) return found.trim();
  }
  return '';
}

function isOriginAllowed(channel: FormChannelRecord, origin?: string): boolean {
  if (!channel.allowed_origins || channel.allowed_origins.length === 0) return true;
  if (channel.allowed_origins.includes('*')) return true;
  if (!origin) return true;
  return channel.allowed_origins.some(
    (allowed) => allowed.toLowerCase() === origin.toLowerCase()
  );
}

function cleanupUploadedFiles(files: Express.Multer.File[] | undefined): void {
  if (!files) return;
  for (const f of files) {
    try {
      if (f.path && fs.existsSync(f.path)) fs.unlinkSync(f.path);
    } catch {
      // ignore
    }
  }
}

/**
 * Universal public website form submission endpoints.
 * Supports JSON, application/x-www-form-urlencoded, AND multipart/form-data (pictures & files!).
 */
export function formsRouter(store: JsonStore, hub: InboxHub, uploadsDir: string): Router {
  fs.mkdirSync(uploadsDir, { recursive: true });
  const router = Router();

  const storage = multer.diskStorage({
    destination: (_req, _file, cb) => cb(null, uploadsDir),
    filename: (_req, file, cb) => {
      const ext = path.extname(file.originalname || '').replace(/[^a-zA-Z0-9.]/g, '').slice(0, 10);
      cb(null, `att_${uuidv4()}${ext}`);
    }
  });

  const upload = multer({
    storage,
    limits: {
      files: MAX_FILES_PER_SUBMISSION,
      fileSize: MAX_FILE_SIZE_BYTES
    },
    fileFilter: (_req, file, cb) => {
      const mime = (file.mimetype || '').toLowerCase();
      if (ALLOWED_MIME_TYPES.has(mime)) {
        cb(null, true);
      } else {
        cb(new Error(`File type not allowed: ${mime || file.originalname}`));
      }
    }
  });

  const maybeMultipart = (req: Request, res: Response, next: NextFunction): void => {
    if (req.is('multipart/form-data')) {
      upload.any()(req, res, (err: unknown) => {
        if (err) {
          const message = err instanceof Error ? err.message : 'File upload error';
          res.status(400).json({ success: false, message });
          return;
        }
        next();
      });
    } else {
      next();
    }
  };

  const submitLimiter = createRateLimiter({
    windowMs: 60_000,
    max: 30,
    keyPrefix: 'form_submit'
  });

  const handleSubmit = (req: Request, res: Response): void => {
    const uploadedFiles = Array.isArray(req.files) ? (req.files as Express.Multer.File[]) : [];

    const channelKey = String(
      req.params.channelKey ||
        req.header('X-Form-Key') ||
        req.body?.form_key ||
        req.body?.channel_key ||
        ''
    ).trim();

    if (!channelKey) {
      cleanupUploadedFiles(uploadedFiles);
      res.status(400).json({
        success: false,
        message: 'Missing form channel key (use /forms/submit/:channelKey or X-Form-Key header)'
      });
      return;
    }

    const channel = store.snapshot.formChannels.find(
      (c) => c.channel_key === channelKey && c.is_active
    );
    if (!channel) {
      cleanupUploadedFiles(uploadedFiles);
      res.status(404).json({ success: false, message: 'Unknown or inactive form channel' });
      return;
    }

    const origin = req.header('Origin') || undefined;
    if (!isOriginAllowed(channel, origin)) {
      cleanupUploadedFiles(uploadedFiles);
      res.status(403).json({ success: false, message: 'Origin not allowed for this form channel' });
      return;
    }

    const rawBody = (req.body && typeof req.body === 'object' ? req.body : {}) as Record<
      string,
      unknown
    >;

    // Honeypot spam protection
    const honeypotName = channel.honeypot_field || '_gotcha';
    const honeypotVal = sanitizeValue(rawBody[honeypotName] ?? rawBody['_hp']);
    if (honeypotVal.length > 0) {
      cleanupUploadedFiles(uploadedFiles);
      res.status(200).json({ success: true, status: 'accepted' });
      return;
    }

    // Build attachments list from uploaded multipart files + optional external URL attachments
    const attachments: FormAttachment[] = [];
    for (const file of uploadedFiles) {
      const attId = `att_${uuidv4()}`;
      attachments.push({
        id: attId,
        name: sanitizeFileName(file.originalname),
        mime_type: (file.mimetype || 'application/octet-stream').toLowerCase(),
        size: file.size || 0,
        url: `/inbox/attachments/${attId}`,
        storage_name: file.filename
      });
    }

    if (Array.isArray(rawBody.attachments)) {
      for (const rawAtt of rawBody.attachments.slice(0, MAX_FILES_PER_SUBMISSION)) {
        if (!rawAtt || typeof rawAtt !== 'object') continue;
        const a = rawAtt as Record<string, unknown>;
        const url = sanitizeValue(a.url);
        if (!url || !/^https?:\/\//i.test(url)) continue;
        attachments.push({
          id: `att_${uuidv4()}`,
          name: sanitizeFileName(sanitizeValue(a.name) || 'attachment'),
          mime_type: sanitizeValue(a.mime_type || a.type || 'application/octet-stream').toLowerCase(),
          size: Number(a.size) || 0,
          url
        });
      }
    }

    // Extract custom text fields
    const fields: Record<string, string> = {};
    const skipKeys = new Set([
      'form_key',
      'channel_key',
      '_gotcha',
      '_hp',
      '_redirect',
      'attachments',
      honeypotName
    ]);

    let count = 0;
    for (const [k, v] of Object.entries(rawBody)) {
      if (skipKeys.has(k) || count >= MAX_FIELDS) continue;
      const cleanKey = k.trim().slice(0, 80);
      const cleanVal = sanitizeValue(v);
      if (cleanKey && cleanVal) {
        fields[cleanKey] = cleanVal;
        count++;
      }
    }

    if (Object.keys(fields).length === 0 && attachments.length === 0) {
      res.status(422).json({ success: false, message: 'Form submission cannot be empty' });
      return;
    }

    const senderName =
      pickFirst(fields, ['name', 'full_name', 'fullname', 'sender_name', 'client_name', 'author']) ||
      'Website Visitor';
    const senderEmail =
      pickFirst(fields, ['email', 'sender_email', 'client_email', 'mail']) || undefined;
    const senderPhone =
      pickFirst(fields, ['phone', 'mobile', 'tel', 'whatsapp', 'sender_phone', 'contact']) ||
      undefined;
    const formName =
      pickFirst(fields, ['form_name', 'form_type', 'form', 'category', 'type']) || channel.name;
    const subject =
      pickFirst(fields, ['subject', 'title', 'project', 'project_name', 'topic', 'service']) ||
      `${formName} from ${senderName}`;
    const message =
      pickFirst(fields, [
        'message',
        'body',
        'details',
        'description',
        'project_details',
        'notes',
        'comment',
        'content'
      ]) ||
      (Object.keys(fields).length > 0
        ? Object.entries(fields)
            .map(([k, v]) => `${k}: ${v}`)
            .join('\n')
        : `Sent ${attachments.length} file attachment(s)`);

    const now = new Date().toISOString();
    const submission: FormSubmissionRecord = {
      _id: `sub_${uuidv4()}`,
      channel_id: channel._id,
      channel_key: channel.channel_key,
      source_name: channel.name,
      form_name: formName,
      sender_name: senderName,
      sender_email: senderEmail,
      sender_phone: senderPhone,
      subject,
      message,
      fields,
      attachments: attachments.length > 0 ? attachments : undefined,
      source_url:
        pickFirst(fields, ['source_url', 'page_url', 'url']) ||
        req.header('Referer') ||
        channel.website_url ||
        undefined,
      ip_address: req.ip,
      user_agent: req.header('User-Agent')?.slice(0, 200),
      status: SUBMISSION_STATUS.NEW,
      is_read: false,
      is_starred: false,
      createdAt: now,
      updatedAt: now
    };

    store.update((draft) => {
      draft.formSubmissions.unshift(submission);
      if (draft.formSubmissions.length > 1000) {
        draft.formSubmissions.length = 1000;
      }
      draft.audit.unshift({
        _id: uuidv4(),
        entity_type: 'FORM_SUBMISSION',
        entity_id: submission._id,
        action: 'RECEIVED',
        details: {
          channel: channel.name,
          form_name: formName,
          sender: senderName,
          attachments: attachments.length
        },
        timestamp: now
      });
    });

    hub.broadcastSubmission(submission, channel.device_id);

    const redirectUrl = sanitizeValue(rawBody['_redirect']);
    if (redirectUrl && /^https?:\/\//i.test(redirectUrl)) {
      res.redirect(303, redirectUrl);
      return;
    }

    res.status(201).json({
      success: true,
      submission_id: submission._id,
      attachments_count: attachments.length,
      received_at: submission.createdAt
    });
  };

  router.post('/submit/:channelKey', submitLimiter, maybeMultipart, handleSubmit);
  router.post('/submit', submitLimiter, maybeMultipart, handleSubmit);

  return router;
}
