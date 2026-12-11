import type {
  AuditLogRecord,
  FormChannelRecord,
  FormSubmissionRecord,
  OrderRecord,
  PaymentEventRecord,
  PaymentRecord,
  WebhookDeviceRecord
} from '@smsforwarder/shared';

export interface DataStore {
  devices: WebhookDeviceRecord[];
  events: PaymentEventRecord[];
  payments: PaymentRecord[];
  orders: OrderRecord[];
  formChannels: FormChannelRecord[];
  formSubmissions: FormSubmissionRecord[];
  audit: AuditLogRecord[];
}

export function emptyStore(): DataStore {
  return {
    devices: [],
    events: [],
    payments: [],
    orders: [],
    formChannels: [],
    formSubmissions: [],
    audit: []
  };
}
