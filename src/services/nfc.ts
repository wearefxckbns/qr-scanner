import {NativeModules} from 'react-native';

interface NfcReaderNative {
  isAvailable(): Promise<string>;
  readCard(
    documentNumber: string,
    dateOfBirth: string,
    expiryDate: string,
  ): Promise<string>;
  stop(): Promise<void>;
}

const nfcReader = NativeModules.NfcReader as NfcReaderNative | undefined;

export interface NfcAvailability {
  supported: boolean;
  enabled: boolean;
}

export interface NfcCardResult {
  uid?: string;
  techs?: string;
  emrtd?: boolean;
  auth?: string;
  paceOids?: string;
  com?: string;
  dg1Mrz?: string;
  dg2ImageBytes?: number;
  sodBytes?: number;
  sodSha256?: string;
}

export async function getNfcAvailability(): Promise<NfcAvailability> {
  if (!nfcReader) {
    return {supported: false, enabled: false};
  }
  return JSON.parse(await nfcReader.isAvailable()) as NfcAvailability;
}

export async function readNfcCard(
  documentNumber: string,
  dateOfBirth: string,
  expiryDate: string,
): Promise<NfcCardResult> {
  if (!nfcReader) {
    throw new Error('NFC is not available on this platform');
  }
  const json = await nfcReader.readCard(documentNumber, dateOfBirth, expiryDate);
  return JSON.parse(json) as NfcCardResult;
}

export async function stopNfcRead(): Promise<void> {
  await nfcReader?.stop();
}
