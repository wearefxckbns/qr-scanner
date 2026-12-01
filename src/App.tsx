import React, {useCallback, useEffect, useRef, useState} from 'react';
import {
  Linking,
  Pressable,
  StatusBar,
  StyleSheet,
  Text,
  TextInput,
  Vibration,
  View,
} from 'react-native';
import Clipboard from '@react-native-clipboard/clipboard';
import {launchImageLibrary} from 'react-native-image-picker';
import {
  Camera,
  useCameraDevice,
  useCameraFormat,
  useCameraPermission,
  useCodeScanner,
  type Code,
} from 'react-native-vision-camera';
import GlassCard from './components/GlassCard';
import {parseQrPayload, scanImageForCode} from './services/qrCore';
import {readNfcCard, type NfcCardResult} from './services/nfc';
import type {QrPayload} from './types';

const TYPE_LABELS: Record<QrPayload['type'], string> = {
  url: 'Link',
  wifi: 'Wi-Fi',
  vcard: 'Contact',
  geo: 'Location',
  tel: 'Phone',
  sms: 'SMS',
  email: 'Email',
  payment: 'Payment',
  text: 'Text',
};

export default function App() {
  const device = useCameraDevice('back');
  const format = useCameraFormat(device, [
    {videoResolution: {width: 1920, height: 1080}},
    {photoResolution: {width: 1920, height: 1080}},
  ]);
  const {hasPermission, requestPermission} = useCameraPermission();
  const cameraRef = useRef<Camera>(null);
  const [torch, setTorch] = useState(false);
  const [cameraError, setCameraError] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [current, setCurrent] = useState<QrPayload | null>(null);
  const [nfcOpen, setNfcOpen] = useState(false);
  const [nfcDocNumber, setNfcDocNumber] = useState('');
  const [nfcDob, setNfcDob] = useState('');
  const [nfcExpiry, setNfcExpiry] = useState('');
  const [nfcStatus, setNfcStatus] = useState<string | null>(null);
  const [nfcResult, setNfcResult] = useState<NfcCardResult | null>(null);
  const lastScanRef = useRef<{value: string; at: number}>({value: '', at: 0});

  useEffect(() => {
    if (!hasPermission) {
      void requestPermission();
    }
  }, [hasPermission, requestPermission]);

  const showValue = useCallback(async (value: string) => {
    Vibration.vibrate(60);
    setNotice(null);
    setCurrent(await parseQrPayload(value));
  }, []);

  const handleCode = useCallback(
    async (code: Code) => {
      const value = code.value;
      if (!value) {
        return;
      }
      const now = Date.now();
      if (lastScanRef.current.value === value && now - lastScanRef.current.at < 2000) {
        return;
      }
      lastScanRef.current = {value, at: now};
      await showValue(value);
    },
    [showValue],
  );

  const codeScanner = useCodeScanner({
    codeTypes: [
      'qr',
      'ean-13',
      'ean-8',
      'upc-a',
      'upc-e',
      'code-128',
      'code-39',
      'code-93',
      'codabar',
      'itf',
      'data-matrix',
      'aztec',
      'pdf-417',
    ],
    onCodeScanned: codes => {
      const first = codes[0];
      if (first) {
        void handleCode(first);
      }
    },
  });

  const scanImage = useCallback(
    async (uri: string) => {
      setCurrent(null);
      setNotice('Reading image...');
      try {
        const value = await Promise.race([
          scanImageForCode(uri),
          new Promise<string>((_, reject) =>
            setTimeout(() => reject(new Error('timeout')), 15000),
          ),
        ]);
        await showValue(value);
      } catch (error) {
        const code =
          error && typeof error === 'object' && 'code' in error
            ? String((error as {code?: unknown}).code)
            : '';
        setCurrent(null);
        setNotice(
          code === 'NO_CODE_FOUND'
            ? 'No code found in that image.'
            : 'Could not read that image. Please try another one.',
        );
      }
    },
    [showValue],
  );

  const pickFromGallery = useCallback(async () => {
    const result = await launchImageLibrary({mediaType: 'photo', selectionLimit: 1});
    if (result.didCancel) {
      return;
    }
    const uri = result.assets?.[0]?.uri;
    if (uri) {
      await scanImage(uri);
    } else {
      setNotice('Could not open that image.');
    }
  }, [scanImage]);

  const capturePhoto = useCallback(async () => {
    try {
      const photo = await cameraRef.current?.takePhoto();
      if (photo?.path) {
        await scanImage(`file://${photo.path}`);
      }
    } catch {
      setNotice('Could not take a photo.');
    }
  }, [scanImage]);

  const readNfc = useCallback(async () => {
    const toMrzDate = (value: string) => {
      const digits = value.replace(/\D/g, '');
      if (digits.length === 8) {
        return digits.slice(4) + digits.slice(2, 4) + digits.slice(0, 2);
      }
      return digits;
    };
    setNfcResult(null);
    setNfcStatus('Chạm CCCD vào mặt sau điện thoại...');
    try {
      const result = await readNfcCard(
        nfcDocNumber.trim(),
        toMrzDate(nfcDob),
        toMrzDate(nfcExpiry),
      );
      setNfcResult(result);
      setNfcStatus('Đọc NFC xong.');
    } catch (error) {
      setNfcStatus(
        error instanceof Error ? error.message : 'Không đọc được NFC.',
      );
    }
  }, [nfcDocNumber, nfcDob, nfcExpiry]);

  const openCurrent = useCallback(async () => {
    if (!current) {
      return;
    }
    const target =
      current.type === 'url'
        ? current.raw
        : current.type === 'tel'
          ? `tel:${current.fields.number ?? ''}`
          : current.type === 'email'
            ? `mailto:${current.fields.address ?? ''}`
            : current.type === 'geo'
              ? `geo:${current.fields.coordinates ?? ''}`
              : null;
    if (target) {
      await Linking.openURL(target).catch(() => undefined);
    }
  }, [current]);

  if (!hasPermission) {
    return (
      <View style={styles.centered}>
        <StatusBar barStyle="light-content" />
        <GlassCard style={styles.permissionCard}>
          <Text style={styles.title}>Camera permission needed</Text>
          <Text style={styles.muted}>
            QR Scanner needs the camera to scan codes.
          </Text>
          <Pressable
            style={styles.glassButton}
            onPress={() => void requestPermission()}>
            <Text style={styles.glassButtonText}>Allow camera</Text>
          </Pressable>
        </GlassCard>
      </View>
    );
  }

  if (!device) {
    return (
      <View style={styles.centered}>
        <StatusBar barStyle="light-content" />
        <Text style={styles.muted}>No camera found on this device.</Text>
      </View>
    );
  }

  return (
    <View style={styles.root}>
      <StatusBar barStyle="light-content" translucent backgroundColor="transparent" />
      <Camera
        ref={cameraRef}
        style={StyleSheet.absoluteFill}
        device={device}
        format={format}
        isActive
        photo
        torch={torch ? 'on' : 'off'}
        codeScanner={codeScanner}
        onInitialized={() => setCameraError(null)}
        onError={error => setCameraError(error.message)}
      />
      {cameraError ? (
        <GlassCard style={styles.errorCard}>
          <Text style={styles.typeLabel}>Camera error</Text>
          <Text style={styles.muted}>{cameraError}</Text>
        </GlassCard>
      ) : null}
      <View style={styles.scanFrame} pointerEvents="none">
        <View style={[styles.corner, styles.cornerTopLeft]} />
        <View style={[styles.corner, styles.cornerTopRight]} />
        <View style={[styles.corner, styles.cornerBottomLeft]} />
        <View style={[styles.corner, styles.cornerBottomRight]} />
      </View>

      <Pressable
        style={[styles.iconButton, styles.torchButton, torch && styles.iconButtonActive]}
        onPress={() => setTorch(previous => !previous)}>
        <Text style={styles.iconText}>⚡</Text>
      </Pressable>

      {notice ? (
        <GlassCard style={styles.noticeCard}>
          <Text style={styles.muted}>{notice}</Text>
        </GlassCard>
      ) : null}

      {current ? (
        <GlassCard style={styles.resultCard}>
          <View style={styles.resultHeader}>
            <Text style={styles.typeLabel}>{TYPE_LABELS[current.type]}</Text>
            <Pressable onPress={() => setCurrent(null)}>
              <Text style={styles.closeText}>✕</Text>
            </Pressable>
          </View>
          <Text style={styles.rawText} selectable>
            {current.raw}
          </Text>
          {Object.entries(current.fields).map(([key, value]) => (
            <Text key={key} style={styles.fieldText}>
              {key}: {value}
            </Text>
          ))}
          <View style={styles.actions}>
            <Pressable
              style={styles.glassButton}
              onPress={() => Clipboard.setString(current.raw)}>
              <Text style={styles.glassButtonText}>Copy</Text>
            </Pressable>
            {current.type === 'url' ||
            current.type === 'tel' ||
            current.type === 'email' ||
            current.type === 'geo' ? (
              <Pressable style={styles.glassButton} onPress={() => void openCurrent()}>
                <Text style={styles.glassButtonText}>Open</Text>
              </Pressable>
            ) : null}
          </View>
        </GlassCard>
      ) : null}

      {nfcOpen ? (
        <GlassCard style={styles.nfcCard}>
          <View style={styles.resultHeader}>
            <Text style={styles.typeLabel}>NFC CCCD</Text>
            <Pressable onPress={() => setNfcOpen(false)}>
              <Text style={styles.closeText}>✕</Text>
            </Pressable>
          </View>
          <TextInput
            style={styles.nfcInput}
            value={nfcDocNumber}
            onChangeText={setNfcDocNumber}
            placeholder="Số CCCD"
            placeholderTextColor="rgba(255,255,255,0.55)"
            keyboardType="number-pad"
          />
          <TextInput
            style={styles.nfcInput}
            value={nfcDob}
            onChangeText={setNfcDob}
            placeholder="Ngày sinh DD/MM/YYYY"
            placeholderTextColor="rgba(255,255,255,0.55)"
            keyboardType="number-pad"
          />
          <TextInput
            style={styles.nfcInput}
            value={nfcExpiry}
            onChangeText={setNfcExpiry}
            placeholder="Ngày hết hạn DD/MM/YYYY"
            placeholderTextColor="rgba(255,255,255,0.55)"
            keyboardType="number-pad"
          />
          <Pressable style={styles.glassButton} onPress={() => void readNfc()}>
            <Text style={styles.glassButtonText}>Đọc NFC</Text>
          </Pressable>
          {nfcStatus ? <Text style={styles.muted}>{nfcStatus}</Text> : null}
          {nfcResult ? (
            <Text style={styles.fieldText} selectable>
              {JSON.stringify(nfcResult, null, 2)}
            </Text>
          ) : null}
        </GlassCard>
      ) : null}

      <View style={styles.bottomBar}>
        <Pressable style={styles.iconButton} onPress={() => void pickFromGallery()}>
          <Text style={styles.iconText}>🖼</Text>
        </Pressable>
        <Pressable style={styles.shutterButton} onPress={() => void capturePhoto()}>
          <View style={styles.shutterInner} />
        </Pressable>
        <Pressable
          style={[styles.iconButton, nfcOpen && styles.iconButtonActive]}
          onPress={() => setNfcOpen(previous => !previous)}>
          <Text style={styles.iconText}>NFC</Text>
        </Pressable>
      </View>
    </View>
  );
}

const styles = StyleSheet.create({
  root: {
    flex: 1,
    backgroundColor: '#000000',
  },
  centered: {
    flex: 1,
    alignItems: 'center',
    justifyContent: 'center',
    padding: 20,
    backgroundColor: '#0d1117',
  },
  permissionCard: {
    alignSelf: 'stretch',
  },
  title: {
    color: '#ffffff',
    fontSize: 20,
    fontWeight: '700',
  },
  errorCard: {
    position: 'absolute',
    top: 110,
    left: 16,
    right: 16,
  },
  scanFrame: {
    position: 'absolute',
    alignSelf: 'center',
    top: '30%',
    width: 250,
    height: 250,
  },
  corner: {
    position: 'absolute',
    width: 36,
    height: 36,
    borderColor: 'rgba(255, 255, 255, 0.9)',
  },
  cornerTopLeft: {
    top: 0,
    left: 0,
    borderTopWidth: 3,
    borderLeftWidth: 3,
    borderTopLeftRadius: 16,
  },
  cornerTopRight: {
    top: 0,
    right: 0,
    borderTopWidth: 3,
    borderRightWidth: 3,
    borderTopRightRadius: 16,
  },
  cornerBottomLeft: {
    bottom: 0,
    left: 0,
    borderBottomWidth: 3,
    borderLeftWidth: 3,
    borderBottomLeftRadius: 16,
  },
  cornerBottomRight: {
    bottom: 0,
    right: 0,
    borderBottomWidth: 3,
    borderRightWidth: 3,
    borderBottomRightRadius: 16,
  },
  iconButton: {
    width: 52,
    height: 52,
    borderRadius: 26,
    alignItems: 'center',
    justifyContent: 'center',
    borderWidth: 1,
    borderColor: 'rgba(255, 255, 255, 0.32)',
    backgroundColor: 'rgba(255, 255, 255, 0.14)',
    shadowColor: '#000000',
    shadowOffset: {width: 0, height: 6},
    shadowOpacity: 0.25,
    shadowRadius: 12,
    elevation: 6,
  },
  iconButtonActive: {
    backgroundColor: 'rgba(255, 213, 79, 0.45)',
  },
  torchButton: {
    position: 'absolute',
    top: 48,
    right: 16,
  },
  iconText: {
    fontSize: 22,
    color: '#ffffff',
  },
  iconSpacer: {
    width: 52,
    height: 52,
  },
  bottomBar: {
    position: 'absolute',
    left: 0,
    right: 0,
    bottom: 36,
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    paddingHorizontal: 32,
  },
  shutterButton: {
    width: 76,
    height: 76,
    borderRadius: 38,
    borderWidth: 4,
    borderColor: 'rgba(255, 255, 255, 0.95)',
    alignItems: 'center',
    justifyContent: 'center',
    backgroundColor: 'rgba(255, 255, 255, 0.12)',
  },
  shutterInner: {
    width: 58,
    height: 58,
    borderRadius: 29,
    backgroundColor: 'rgba(255, 255, 255, 0.95)',
  },
  noticeCard: {
    position: 'absolute',
    left: 16,
    right: 16,
    bottom: 140,
  },
  nfcCard: {
    position: 'absolute',
    left: 16,
    right: 16,
    bottom: 140,
    gap: 8,
  },
  nfcInput: {
    color: '#ffffff',
    borderWidth: 1,
    borderColor: 'rgba(255, 255, 255, 0.32)',
    borderRadius: 12,
    paddingHorizontal: 12,
    paddingVertical: 8,
    backgroundColor: 'rgba(255, 255, 255, 0.10)',
  },
  resultCard: {
    position: 'absolute',
    left: 16,
    right: 16,
    bottom: 140,
  },
  resultHeader: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
  },
  closeText: {
    color: 'rgba(255, 255, 255, 0.85)',
    fontSize: 16,
    fontWeight: '700',
    paddingHorizontal: 6,
  },
  typeLabel: {
    color: 'rgba(255, 255, 255, 0.72)',
    fontSize: 12,
    fontWeight: '700',
    letterSpacing: 1,
    textTransform: 'uppercase',
    marginBottom: 6,
  },
  rawText: {
    color: '#ffffff',
    fontSize: 15,
    lineHeight: 21,
  },
  fieldText: {
    color: 'rgba(255, 255, 255, 0.82)',
    fontSize: 13,
    marginTop: 4,
  },
  muted: {
    color: 'rgba(255, 255, 255, 0.72)',
    fontSize: 14,
    lineHeight: 20,
  },
  actions: {
    flexDirection: 'row',
    gap: 10,
    marginTop: 12,
  },
  glassButton: {
    borderRadius: 999,
    borderWidth: 1,
    borderColor: 'rgba(255, 255, 255, 0.32)',
    backgroundColor: 'rgba(255, 255, 255, 0.14)',
    paddingHorizontal: 16,
    paddingVertical: 9,
    shadowColor: '#000000',
    shadowOffset: {width: 0, height: 6},
    shadowOpacity: 0.25,
    shadowRadius: 12,
    elevation: 6,
  },
  glassButtonText: {
    color: '#ffffff',
    fontSize: 14,
    fontWeight: '600',
  },
});
