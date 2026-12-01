import {NativeModules} from 'react-native';
import type {QrPayload} from '../types';

interface QrCoreNative {
  parsePayload(input: string): Promise<string>;
  scanImage(uri: string): Promise<string>;
}

const nativeCore = NativeModules.QrCore as QrCoreNative | undefined;

const BANK_NAMES: Record<string, string> = {
  '970403': 'Sacombank',
  '970405': 'Agribank',
  '970407': 'Techcombank',
  '970415': 'VietinBank',
  '970416': 'ACB',
  '970418': 'BIDV',
  '970422': 'MB Bank',
  '970423': 'TPBank',
  '970426': 'MSB',
  '970429': 'SCB',
  '970431': 'Eximbank',
  '970432': 'VPBank',
  '970436': 'Vietcombank',
  '970437': 'HDBank',
  '970438': 'BaoVietBank',
  '970440': 'SeABank',
  '970441': 'VIB',
  '970443': 'SHB',
  '970448': 'OCB',
  '970449': 'LPBank',
};

function parseTlv(value: string): Array<[string, string]> {
  const items: Array<[string, string]> = [];
  let index = 0;
  while (index + 4 <= value.length) {
    const tag = value.slice(index, index + 2);
    const length = Number(value.slice(index + 2, index + 4));
    if (!Number.isFinite(length)) {
      break;
    }
    const start = index + 4;
    const end = start + length;
    if (end > value.length) {
      break;
    }
    items.push([tag, value.slice(start, end)]);
    index = end;
  }
  return items;
}

function parseEmvco(raw: string): QrPayload {
  const fields: Record<string, string> = {};
  for (const [tag, value] of parseTlv(raw)) {
    const tagNumber = Number(tag);
    if (tagNumber >= 26 && tagNumber <= 51) {
      const subItems = parseTlv(value);
      const guid = subItems.find(([subTag]) => subTag === '00')?.[1] ?? '';
      if (guid === 'A000000727') {
        fields.provider = 'VietQR';
        const accountInfo = subItems.find(([subTag]) => subTag === '01')?.[1] ?? '';
        if (accountInfo.length > 6) {
          const bin = accountInfo.slice(0, 6);
          fields.bank = BANK_NAMES[bin] ?? `BIN ${bin}`;
          fields.account = accountInfo.slice(6);
        }
      } else if (guid.toLowerCase().includes('zalopay')) {
        fields.provider = 'ZaloPay';
      } else if (guid) {
        fields.provider = guid;
      }
    } else if (tag === '53') {
      fields.currency = value === '704' ? 'VND' : value;
    } else if (tag === '54') {
      fields.amount = value;
    } else if (tag === '58') {
      fields.country = value;
    } else if (tag === '59') {
      fields.name = value;
    } else if (tag === '60') {
      fields.city = value;
    } else if (tag === '62') {
      for (const [subTag, subValue] of parseTlv(value)) {
        if (subTag === '01') {
          fields.bill = subValue;
        } else if (subTag === '08') {
          fields.content = subValue;
        }
      }
    }
  }
  return {type: 'payment', raw, fields};
}

function fallbackParse(raw: string): QrPayload {
  const value = raw.trim();
  if (/^https?:\/\//i.test(value)) {
    return {type: 'url', raw, fields: {url: value}};
  }
  if (/^WIFI:/i.test(value)) {
    return {type: 'wifi', raw, fields: {}};
  }
  if (/^BEGIN:VCARD/i.test(value)) {
    return {type: 'vcard', raw, fields: {}};
  }
  if (/^geo:/i.test(value)) {
    return {type: 'geo', raw, fields: {coordinates: value.slice(4)}};
  }
  if (/^tel:/i.test(value)) {
    return {type: 'tel', raw, fields: {number: value.slice(4)}};
  }
  if (/^(sms|smsto):/i.test(value)) {
    return {type: 'sms', raw, fields: {}};
  }
  if (/^mailto:/i.test(value)) {
    return {type: 'email', raw, fields: {address: value.slice(7)}};
  }
  if (value.startsWith('000201')) {
    return parseEmvco(value);
  }
  return {type: 'text', raw, fields: {}};
}

export async function parseQrPayload(raw: string): Promise<QrPayload> {
  if (nativeCore?.parsePayload) {
    try {
      const json = await nativeCore.parsePayload(raw);
      const parsed = JSON.parse(json) as QrPayload;
      if (parsed && typeof parsed.type === 'string') {
        return parsed;
      }
    } catch {
      // Fall through to the TypeScript fallback below.
    }
  }
  return fallbackParse(raw);
}

export async function scanImageForCode(uri: string): Promise<string> {
  if (!nativeCore?.scanImage) {
    throw new Error('Image scanning is not available');
  }
  return nativeCore.scanImage(uri);
}
