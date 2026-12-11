import { Router, Response, Request } from 'express';
import { v4 as uuidv4 } from 'uuid';
import {
  DEFAULT_CURRENCY,
  FormChannelRecord,
  ORDER_STATUS,
  OrderRecord,
  WebhookDeviceRecord
} from '@smsforwarder/shared';
import { JsonStore } from '../store/jsonStore';
import { createAdminAuth } from '../middleware/auth';
import crypto from 'crypto';

export function adminRouter(store: JsonStore, adminToken: string): Router {
  const router = Router();
  router.use(createAdminAuth(adminToken));

  router.get('/health-detail', (_req, res: Response) => {
    const s = store.snapshot;
    res.json({
      success: true,
      counts: {
        devices: s.devices.length,
        events: s.events.length,
        payments: s.payments.length,
        orders: s.orders.length,
        formChannels: s.formChannels.length,
        formSubmissions: s.formSubmissions.length,
        audit: s.audit.length
      }
    });
  });

  router.get('/devices', (_req, res: Response) => {
    res.json({ success: true, devices: store.snapshot.devices });
  });

  router.post('/devices', (req: Request, res: Response) => {
    const device_id = String(req.body.device_id || '').trim();
    const device_name = String(req.body.device_name || 'Gateway').trim();
    if (!device_id) {
      res.status(422).json({ success: false, message: 'device_id required' });
      return;
    }
    if (store.snapshot.devices.some((d) => d.device_id === device_id)) {
      res.status(409).json({ success: false, message: 'device_id already exists' });
      return;
    }

    const record: WebhookDeviceRecord = {
      _id: uuidv4(),
      device_id,
      device_name,
      api_token: String(req.body.api_token || crypto.randomBytes(24).toString('hex')),
      hmac_secret: String(req.body.hmac_secret || crypto.randomBytes(32).toString('hex')),
      is_active: true,
      last_seen_at: null,
      registered_at: new Date().toISOString(),
      metadata: req.body.metadata || {}
    };

    store.update((draft) => {
      draft.devices.push(record);
      draft.audit.unshift({
        _id: uuidv4(),
        entity_type: 'DEVICE',
        entity_id: record._id,
        action: 'REGISTERED',
        details: { device_id },
        timestamp: new Date().toISOString()
      });
    });

    res.status(201).json({ success: true, device: record });
  });

  router.get('/events', (_req, res: Response) => {
    res.json({ success: true, events: store.snapshot.events.slice(0, 200) });
  });

  router.get('/payments', (_req, res: Response) => {
    res.json({ success: true, payments: store.snapshot.payments.slice(0, 200) });
  });

  router.get('/orders', (_req, res: Response) => {
    res.json({ success: true, orders: store.snapshot.orders.slice(0, 200) });
  });

  router.post('/orders', (req: Request, res: Response) => {
    const amount = Number(req.body.amount);
    const customer = req.body.customer || {};
    if (!Number.isFinite(amount) || amount <= 0) {
      res.status(422).json({ success: false, message: 'Valid amount required' });
      return;
    }
    if (!customer.name || !customer.phone) {
      res.status(422).json({ success: false, message: 'customer.name and customer.phone required' });
      return;
    }

    const order: OrderRecord = {
      _id: uuidv4(),
      order_number: String(req.body.order_number || `ORD-${Date.now()}`),
      customer: {
        name: String(customer.name),
        phone: String(customer.phone),
        email: customer.email ? String(customer.email) : undefined
      },
      amount,
      currency: String(req.body.currency || DEFAULT_CURRENCY),
      status: ORDER_STATUS.PENDING,
      delivery_type: req.body.delivery_type || 'MANUAL',
      delivery_info: req.body.delivery_info || {},
      createdAt: new Date().toISOString(),
      paidAt: null,
      deliveredAt: null
    };

    store.update((draft) => {
      draft.orders.unshift(order);
      draft.audit.unshift({
        _id: uuidv4(),
        entity_type: 'ORDER',
        entity_id: order._id,
        action: 'CREATED',
        details: { order_number: order.order_number, amount },
        timestamp: new Date().toISOString()
      });
    });

    res.status(201).json({ success: true, order });
  });

  router.get('/audit', (_req, res: Response) => {
    res.json({ success: true, audit: store.snapshot.audit.slice(0, 200) });
  });

  // ---- Website Form Channels (Website -> Phone Inbox) ----

  router.get('/channels', (_req, res: Response) => {
    res.json({ success: true, channels: store.snapshot.formChannels });
  });

  router.post('/channels', (req: Request, res: Response) => {
    const name = String(req.body.name || '').trim();
    if (!name) {
      res.status(422).json({ success: false, message: 'Channel name is required' });
      return;
    }

    const channelKey = String(
      req.body.channel_key || `frm_${crypto.randomBytes(12).toString('hex')}`
    ).trim();

    if (store.snapshot.formChannels.some((c) => c.channel_key === channelKey)) {
      res.status(409).json({ success: false, message: 'channel_key already exists' });
      return;
    }

    const allowedOrigins: string[] = Array.isArray(req.body.allowed_origins)
      ? req.body.allowed_origins.map((o: unknown) => String(o).trim()).filter(Boolean)
      : [];

    const channel: FormChannelRecord = {
      _id: uuidv4(),
      channel_key: channelKey,
      name,
      website_url: req.body.website_url ? String(req.body.website_url).trim() : undefined,
      device_id: req.body.device_id ? String(req.body.device_id).trim() : undefined,
      allowed_origins: allowedOrigins,
      honeypot_field: req.body.honeypot_field ? String(req.body.honeypot_field).trim() : '_gotcha',
      is_active: true,
      createdAt: new Date().toISOString()
    };

    store.update((draft) => {
      draft.formChannels.unshift(channel);
      draft.audit.unshift({
        _id: uuidv4(),
        entity_type: 'FORM_CHANNEL',
        entity_id: channel._id,
        action: 'CREATED',
        details: { name: channel.name, channel_key: channel.channel_key },
        timestamp: channel.createdAt
      });
    });

    res.status(201).json({ success: true, channel });
  });

  router.delete('/channels/:id', (req: Request, res: Response) => {
    const id = req.params.id;
    const exists = store.snapshot.formChannels.some((c) => c._id === id || c.channel_key === id);
    if (!exists) {
      res.status(404).json({ success: false, message: 'Channel not found' });
      return;
    }

    store.update((draft) => {
      draft.formChannels = draft.formChannels.filter((c) => c._id !== id && c.channel_key !== id);
    });

    res.json({ success: true, deleted: id });
  });

  router.get('/submissions', (_req, res: Response) => {
    res.json({ success: true, submissions: store.snapshot.formSubmissions.slice(0, 200) });
  });

  // ---- Device key rotation / toggle ----

  router.patch('/devices/:deviceId', (req: Request, res: Response) => {
    const deviceId = req.params.deviceId;
    const exists = store.snapshot.devices.some((d) => d.device_id === deviceId);
    if (!exists) {
      res.status(404).json({ success: false, message: 'Device not found' });
      return;
    }

    let updated: WebhookDeviceRecord | undefined;
    store.update((draft) => {
      const target = draft.devices.find((d) => d.device_id === deviceId);
      if (!target) return;
      if (typeof req.body.is_active === 'boolean') target.is_active = req.body.is_active;
      if (typeof req.body.device_name === 'string' && req.body.device_name.trim()) {
        target.device_name = req.body.device_name.trim();
      }
      if (req.body.rotate_keys === true) {
        target.api_token = crypto.randomBytes(24).toString('hex');
        target.hmac_secret = crypto.randomBytes(32).toString('hex');
      }
      updated = target;
    });

    res.json({ success: true, device: updated });
  });

  return router;
}
