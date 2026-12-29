import path from 'path';
import dotenv from 'dotenv';
import express from 'express';
import cors from 'cors';
import { JsonStore } from './store/jsonStore';
import { jsonWithRawBody, RawBodyRequest } from './middleware/rawBody';
import { createRateLimiter, securityHeaders } from './middleware/security';
import { webhookRouter } from './routes/webhook';
import { adminRouter } from './routes/admin';
import { formsRouter } from './routes/forms';
import { inboxRouter } from './routes/inbox';
import { InboxHub } from './services/inboxHub';

dotenv.config({ path: path.resolve(process.cwd(), '.env') });

const PORT = Number(process.env.PORT || 8787);
const HOST = process.env.HOST || '0.0.0.0';
const ADMIN_TOKEN = process.env.ADMIN_TOKEN || 'change-me-admin-token';
const DATA_DIR = path.resolve(process.cwd(), process.env.DATA_DIR || './data');
const UPLOADS_DIR = path.join(DATA_DIR, 'uploads');
const TIMESTAMP_TOLERANCE_MS = Number(process.env.TIMESTAMP_TOLERANCE_MS || 300000);

const store = new JsonStore(DATA_DIR);
const inboxHub = new InboxHub();
const app = express();

app.disable('x-powered-by');
app.set('trust proxy', 1);
app.use(securityHeaders);
app.use(cors());
app.use(
  express.json({
    limit: '100kb',
    verify: (req, _res, buf, encoding) => {
      jsonWithRawBody(
        req as RawBodyRequest,
        _res as express.Response,
        buf,
        encoding as BufferEncoding
      );
    }
  })
);
app.use(express.urlencoded({ extended: true, limit: '100kb' }));

const apiLimiter = createRateLimiter({
  windowMs: 60_000,
  max: 120,
  keyPrefix: 'api'
});

app.get('/', (_req, res) => {
  res.json({
    success: true,
    service: 'sms-to-sky-webhook',
    status: 'running',
    endpoints: {
      health: '/health',
      sms_webhook: 'POST /webhook/payments',
      website_forms: 'POST /forms/submit/:channelKey',
      phone_inbox: 'GET /inbox/submissions',
      phone_stream: 'GET /inbox/stream'
    },
    time: new Date().toISOString()
  });
});

app.get('/health', (_req, res) => {
  res.json({
    success: true,
    service: 'sms-to-sky-webhook',
    sse_clients: inboxHub.activeConnections,
    time: new Date().toISOString()
  });
});

app.use('/webhook', apiLimiter, webhookRouter(store, TIMESTAMP_TOLERANCE_MS));
app.use('/forms', formsRouter(store, inboxHub, UPLOADS_DIR));
app.use('/inbox', apiLimiter, inboxRouter(store, inboxHub, ADMIN_TOKEN, TIMESTAMP_TOLERANCE_MS, UPLOADS_DIR));
app.use('/admin', apiLimiter, adminRouter(store, ADMIN_TOKEN));

app.use((_req, res) => {
  res.status(404).json({ success: false, message: 'Not found' });
});

app.listen(PORT, HOST, () => {
  console.log(`SMS & Web Inbox server listening on http://${HOST}:${PORT}`);
  console.log(`Outbound SMS Webhook: POST /webhook/payments`);
  console.log(`Public Website Forms: POST /forms/submit/:channelKey`);
  console.log(`Phone Website Inbox:  GET  /inbox/submissions & GET /inbox/stream`);
  console.log(`Admin API:            /admin/* (header X-Admin-Token)`);
  console.log(`Data dir:             ${DATA_DIR}`);
});
