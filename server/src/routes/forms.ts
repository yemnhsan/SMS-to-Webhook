import { Router, Request, Response } from 'express';
import { v4 as uuidv4 } from 'uuid';
import {
  FormChannelRecord,
  FormSubmissionRecord,
  SUBMISSION_STATUS
} from '@smsforwarder/shared';
import { JsonStore } from '../store/jsonStore';
import { InboxHub } from '../services/inboxHub';
import { createRateLimiter } from '../middleware/security';

const MAX_FIELD_LEN = 4000;
const MAX_FIELDS = 50;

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
  if (!origin) return true; // server-to-server or curl
  return channel.allowed_origins.some(
    (allowed) => allowed.toLowerCase() === origin.toLowerCase()
  );
}

/**
 * Universal public website form submission endpoints.
 * Any website (contact form, contract form, booking form, quote request, etc.)
 * can POST JSON or application/x-www-form-urlencoded here.
 */
export function formsRouter(store: JsonStore, hub: InboxHub): Router {
  const router = Router();

  // Protect public form submission endpoint from spam floods
  const submitLimiter = createRateLimiter({
    windowMs: 60_000,
    max: 30,
    keyPrefix: 'form_submit'
  });

  const handleSubmit = (req: Request, res: Response): void => {
    const channelKey = String(
      req.params.channelKey ||
        req.header('X-Form-Key') ||
        req.body?.form_key ||
        req.body?.channel_key ||
        ''
    ).trim();

    if (!channelKey) {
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
      res.status(404).json({ success: false, message: 'Unknown or inactive form channel' });
      return;
    }

    const origin = req.header('Origin') || undefined;
    if (!isOriginAllowed(channel, origin)) {
      res.status(403).json({ success: false, message: 'Origin not allowed for this form channel' });
      return;
    }

    const rawBody = (req.body && typeof req.body === 'object' ? req.body : {}) as Record<
      string,
      unknown
    >;

    // Honeypot spam protection: silently accept but don't store if filled
    const honeypotName = channel.honeypot_field || '_gotcha';
    const honeypotVal = sanitizeValue(rawBody[honeypotName] ?? rawBody['_hp']);
    if (honeypotVal.length > 0) {
      res.status(200).json({ success: true, status: 'accepted' });
      return;
    }

    // Extract all custom fields cleanly
    const fields: Record<string, string> = {};
    const skipKeys = new Set([
      'form_key',
      'channel_key',
      '_gotcha',
      '_hp',
      '_redirect',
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

    if (Object.keys(fields).length === 0) {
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
      Object.entries(fields)
        .map(([k, v]) => `${k}: ${v}`)
        .join('\n');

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
      // Keep the latest 1000 submissions in JSON store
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
          sender: senderName
        },
        timestamp: now
      });
    });

    // Push instantly to any connected Android phone over SSE
    hub.broadcastSubmission(submission, channel.device_id);

    // Optional redirect for plain HTML <form action="..."> submissions
    const redirectUrl = sanitizeValue(rawBody['_redirect']);
    if (redirectUrl && /^https?:\/\//i.test(redirectUrl)) {
      res.redirect(303, redirectUrl);
      return;
    }

    res.status(201).json({
      success: true,
      submission_id: submission._id,
      received_at: submission.createdAt
    });
  };

  router.post('/submit/:channelKey', submitLimiter, handleSubmit);
  router.post('/submit', submitLimiter, handleSubmit);

  return router;
}
