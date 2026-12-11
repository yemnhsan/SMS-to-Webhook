import { Response, NextFunction } from 'express';
import { JsonStore } from '../store/jsonStore';
import { timingSafeEqualHex, verifyWebhookSignature } from '../security/hmac';
import { RawBodyRequest } from './rawBody';
import { ReplayGuard } from './security';
import { WebhookDeviceRecord } from '@smsforwarder/shared';

export type AuthenticatedRequest = RawBodyRequest & {
  device?: WebhookDeviceRecord;
};

function findActiveDevice(
  store: JsonStore,
  deviceId: string,
  apiToken: string
): WebhookDeviceRecord | undefined {
  const device = store.snapshot.devices.find((d) => d.device_id === deviceId && d.is_active);
  if (!device) return undefined;
  if (!timingSafeEqualHex(device.api_token, apiToken)) return undefined;
  return device;
}

export function createWebhookAuth(store: JsonStore, toleranceMs: number) {
  const replayGuard = new ReplayGuard(toleranceMs + 30_000);

  return (req: AuthenticatedRequest, res: Response, next: NextFunction): void => {
    const apiToken = String(req.header('X-Api-Token') || '');
    const signature = String(req.header('X-Signature') || '');
    const deviceId = String(req.header('X-Device-Id') || '');
    const timestamp = String(req.header('X-Timestamp') || '');
    const nonce = String(req.header('X-Nonce') || '');
    const rawBody = req.rawBody || '';

    if (!apiToken || !signature || !deviceId || !timestamp || !rawBody) {
      res.status(401).json({ success: false, message: 'Missing auth headers or body' });
      return;
    }

    const ts = Number(timestamp);
    if (!Number.isFinite(ts) || Math.abs(Date.now() - ts) > toleranceMs) {
      res.status(401).json({ success: false, message: 'Timestamp outside allowed window' });
      return;
    }

    const device = findActiveDevice(store, deviceId, apiToken);
    if (!device) {
      res.status(401).json({ success: false, message: 'Unknown or inactive device' });
      return;
    }

    if (!verifyWebhookSignature(device.hmac_secret, timestamp, rawBody, signature)) {
      store.update((draft) => {
        draft.audit.unshift({
          _id: `aud_${Date.now()}`,
          entity_type: 'SECURITY',
          entity_id: deviceId,
          action: 'HMAC_FAILED',
          details: { ip: req.ip },
          timestamp: new Date().toISOString()
        });
      });
      res.status(401).json({ success: false, message: 'Invalid signature' });
      return;
    }

    const replayKey = nonce ? `nonce:${deviceId}:${nonce}` : `sig:${deviceId}:${timestamp}:${signature}`;
    if (!replayGuard.checkAndRemember(replayKey)) {
      res.status(409).json({ success: false, message: 'Replayed request rejected' });
      return;
    }

    req.device = device;
    next();
  };
}

/**
 * Authenticates mobile app requests to the Website Inbox endpoints (GET/PATCH/DELETE/SSE).
 * Supports:
 *  1) Signed device headers: X-Api-Token + X-Device-Id (+ optional X-Timestamp + X-Signature for GET/PATCH)
 *  2) Admin token via X-Admin-Token or Bearer token (convenient for testing/admin)
 */
export function createDeviceOrAdminAuth(
  store: JsonStore,
  adminToken: string,
  toleranceMs: number
) {
  return (req: AuthenticatedRequest, res: Response, next: NextFunction): void => {
    const bearer = req.header('Authorization')?.replace(/^Bearer\s+/i, '').trim() || '';
    const adminHeader = String(req.header('X-Admin-Token') || '').trim();
    const candidateAdmin = adminHeader || bearer;

    if (adminToken && candidateAdmin && timingSafeEqualHex(adminToken, candidateAdmin)) {
      next();
      return;
    }

    const apiToken = String(req.header('X-Api-Token') || req.query.api_token || '').trim();
    const deviceId = String(req.header('X-Device-Id') || req.query.device_id || '').trim();
    const timestamp = String(req.header('X-Timestamp') || '').trim();
    const signature = String(req.header('X-Signature') || '').trim();

    if (!apiToken || !deviceId) {
      res.status(401).json({ success: false, message: 'Device or admin auth required' });
      return;
    }

    const device = findActiveDevice(store, deviceId, apiToken);
    if (!device) {
      res.status(401).json({ success: false, message: 'Unknown or inactive device' });
      return;
    }

    // If signature & timestamp are provided, verify them strictly
    if (signature || timestamp) {
      const ts = Number(timestamp);
      if (!Number.isFinite(ts) || Math.abs(Date.now() - ts) > toleranceMs) {
        res.status(401).json({ success: false, message: 'Timestamp outside allowed window' });
        return;
      }
      const signedPayload = req.rawBody && req.rawBody.length > 0 ? req.rawBody : `${req.method}:${req.originalUrl}`;
      if (!verifyWebhookSignature(device.hmac_secret, timestamp, signedPayload, signature)) {
        res.status(401).json({ success: false, message: 'Invalid signature' });
        return;
      }
    }

    req.device = device;
    next();
  };
}

export function createAdminAuth(adminToken: string) {
  return (req: RawBodyRequest, res: Response, next: NextFunction): void => {
    const token = String(
      req.header('X-Admin-Token') || req.header('Authorization')?.replace(/^Bearer\s+/i, '') || ''
    ).trim();
    if (!adminToken || !token || !timingSafeEqualHex(adminToken, token)) {
      res.status(401).json({ success: false, message: 'Admin auth required' });
      return;
    }
    next();
  };
}
