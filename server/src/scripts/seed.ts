import path from 'path';
import dotenv from 'dotenv';
import { v4 as uuidv4 } from 'uuid';
import { JsonStore } from '../store/jsonStore';

dotenv.config({ path: path.resolve(process.cwd(), '.env') });

const dataDir = path.resolve(process.cwd(), process.env.DATA_DIR || './data');
const store = new JsonStore(dataDir);

const deviceId = process.env.SEED_DEVICE_ID || 'android-demo-device';
let device = store.snapshot.devices.find((d) => d.device_id === deviceId);

if (!device) {
  device = {
    _id: uuidv4(),
    device_id: deviceId,
    device_name: process.env.SEED_DEVICE_NAME || 'Demo Gateway',
    api_token: process.env.SEED_API_TOKEN || 'demo-api-token',
    hmac_secret: process.env.SEED_HMAC_SECRET || 'demo-hmac-secret',
    is_active: true,
    last_seen_at: null,
    registered_at: new Date().toISOString(),
    metadata: { seeded: true }
  };
  store.update((draft) => {
    draft.devices.push(device!);
  });
}

const channelKey = process.env.SEED_FORM_KEY || 'demo-contact-form';
let channel = store.snapshot.formChannels.find((c) => c.channel_key === channelKey);

if (!channel) {
  channel = {
    _id: uuidv4(),
    channel_key: channelKey,
    name: 'Website Contact & Contract Form',
    website_url: 'https://example.com',
    device_id: device.device_id,
    allowed_origins: [],
    honeypot_field: '_gotcha',
    is_active: true,
    createdAt: new Date().toISOString()
  };
  store.update((draft) => {
    draft.formChannels.push(channel!);
  });
}

const port = process.env.PORT || 8787;
console.log('Seeded device & website form channel:');
console.log(JSON.stringify({ device, channel }, null, 2));
console.log(`\nOutbound SMS Webhook: http://<your-pc-ip>:${port}/webhook/payments`);
console.log(`Website Form POST:    http://<your-pc-ip>:${port}/forms/submit/${channel.channel_key}`);
console.log(`Phone Website Inbox:  http://<your-pc-ip>:${port}/inbox/submissions`);
console.log(`(Emulator host loopback uses 10.0.2.2 instead of <your-pc-ip>)`);
