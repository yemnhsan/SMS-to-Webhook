import { Response } from 'express';
import { FormSubmissionRecord } from '@smsforwarder/shared';

interface SseClient {
  id: string;
  deviceId?: string;
  res: Response;
}

/**
 * Broadcasts newly received website form submissions in real time
 * to connected Android phones over Server-Sent Events (SSE).
 */
export class InboxHub {
  private clients = new Map<string, SseClient>();

  addClient(id: string, res: Response, deviceId?: string): void {
    this.clients.set(id, { id, deviceId, res });
  }

  removeClient(id: string): void {
    this.clients.delete(id);
  }

  broadcastSubmission(submission: FormSubmissionRecord, targetDeviceId?: string): void {
    const payload = `event: submission\ndata: ${JSON.stringify(submission)}\n\n`;
    for (const [id, client] of this.clients) {
      if (targetDeviceId && client.deviceId && client.deviceId !== targetDeviceId) {
        continue;
      }
      try {
        client.res.write(payload);
      } catch {
        this.clients.delete(id);
      }
    }
  }

  get activeConnections(): number {
    return this.clients.size;
  }
}
