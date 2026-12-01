export type QrPayloadType =
  | 'url'
  | 'wifi'
  | 'vcard'
  | 'geo'
  | 'tel'
  | 'sms'
  | 'email'
  | 'payment'
  | 'text';

export interface QrPayload {
  type: QrPayloadType;
  raw: string;
  fields: Record<string, string>;
}

export interface ScanRecord {
  id: string;
  payload: QrPayload;
  scannedAt: number;
}
