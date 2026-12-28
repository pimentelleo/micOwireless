import { useCallback, useEffect, useMemo, useRef, useState, type CSSProperties } from "react";
import { getVersion } from "@tauri-apps/api/app";
import { invoke } from "@tauri-apps/api/core";
import { openUrl } from "@tauri-apps/plugin-opener";
import { relaunch } from "@tauri-apps/plugin-process";
import { check, type Update } from "@tauri-apps/plugin-updater";
import QRCode from "qrcode";
import { getTranslations, type LanguagePref, type ThemePref } from "./i18n";
import "./App.css";

type TabId = "home" | "pair" | "diagnostics" | "settings";

type ConnectedPhone = {
  connected: boolean;
  ip: string;
  sourcePort: number;
  deviceName: string | null;
  sessionId: string;
  sampleRate: number;
  channels: number;
  encrypted: boolean;
  codec: string;
  lastSeenMs: number;
};

type ReceiverStatus = {
  running: boolean;
  muted: boolean;
  gainPercent: number;
  audioLevel: number;
  outputSampleRate: number;
  outputChannels: number;
  latencyMs: number | null;
  packetsReceived: number;
  packetsDropped: number;
  droppedSamples: number;
  decryptFailures: number;
  parseErrors: number;
  discoveryRequests: number;
  activeBindIp: string | null;
  activeBindInterface: string | null;
  connectedPhone: ConnectedPhone | null;
  lastError: string | null;
};

type NetworkInterfaceInfo = {
  name: string;
  ip: string;
};

type HostInfo = {
  hostId: string;
  hostName: string;
};

type FirewallStatus = {
  status: "ok" | "warning" | "blocked" | "unknown";
  reasonCode: string;
  networkCategory: string;
  firewallEnabled: boolean;
  hasAllowRule: boolean;
  hasBlockRule: boolean;
  audioPort: number;
  discoveryPort: number;
  summary: string;
  fixCommand: string;
};

type VirtualAudioStatus = {
  hasVirtualDevice: boolean;
  recommendedDevice: string | null;
  detectedVirtualDevices: string[];
  defaultOutputDevice: string | null;
  defaultIsVirtual: boolean;
};

type VbCableInstallResult = {
  virtualAudio: VirtualAudioStatus;
  previousDefaultDevice: string | null;
  defaultChangedToVirtual: boolean;
  rebootRecommended: boolean;
  downloadUrl: string;
};

type DesktopSettings = {
  port: number;
  selectedDevice: string;
  selectedInterface: string;
  hostId: string;
  secureMode: boolean;
  pairCode: string;
  jitterStartupPackets: number;
  jitterMaxPendingPackets: number;
  maxBufferMs: number;
  gainPercent: number;
  autoStartReceiver: boolean;
  closeToTray: boolean;
  startMinimized: boolean;
  language: LanguagePref;
  theme: ThemePref;
};

const receiverSampleRate = 48_000;
const LED_SEGMENTS = 20;

const defaultStatus: ReceiverStatus = {
  running: false,
  muted: false,
  gainPercent: 100,
  audioLevel: 0,
  outputSampleRate: 0,
  outputChannels: 0,
  latencyMs: null,
  packetsReceived: 0,
  packetsDropped: 0,
  droppedSamples: 0,
  decryptFailures: 0,
  parseErrors: 0,
  discoveryRequests: 0,
  activeBindIp: null,
  activeBindInterface: null,
  connectedPhone: null,
  lastError: null,
};

function generatePairCode(length = 8): string {
  const alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
  const random = crypto.getRandomValues(new Uint32Array(length));
  return Array.from(random)
    .map((value) => alphabet[value % alphabet.length])
    .join("");
}

function isVirtualDeviceName(name: string): boolean {
  const lower = name.toLowerCase();
  return (
    lower.includes("cable input") ||
    lower.includes("voicemeeter") ||
    lower.includes("virtual audio cable") ||
    lower.includes("steam streaming") ||
    lower.includes("wave link") ||
    lower.includes("steelseries sonar")
  );
}

function formatDb(level: number, active: boolean, muted: boolean): string {
  if (!active || muted || level <= 0.002) {
    return "-∞ dB";
  }
  const db = Math.max(-48, Math.min(0, 20 * Math.log10(level)));
  return `${db.toFixed(1)} dB`;
}

function MicIcon({ size = 18 }: { size?: number }) {
  return (
    <svg width={size} height={size} viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2.1" strokeLinecap="round" strokeLinejoin="round">
      <path d="M12 2a3 3 0 0 0-3 3v7a3 3 0 0 0 6 0V5a3 3 0 0 0-3-3Z" />
      <path d="M19 10v2a7 7 0 0 1-14 0v-2" />
      <line x1="12" x2="12" y1="19" y2="22" />
    </svg>
  );
}

function MicOffIcon({ size = 18 }: { size?: number }) {
  return (
    <svg width={size} height={size} viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2.1" strokeLinecap="round" strokeLinejoin="round">
      <line x1="2" x2="22" y1="2" y2="22" />
      <path d="M18.89 13.23A7.12 7.12 0 0 0 19 12v-2" />
      <path d="M5 10v2a7 7 0 0 0 12 5" />
      <path d="M15 9.34V5a3 3 0 0 0-5.68-1.33" />
      <path d="M9 9v3a3 3 0 0 0 5.12 2.12" />
      <line x1="12" x2="12" y1="19" y2="22" />
    </svg>
  );
}

function QrIcon({ size = 18 }: { size?: number }) {
  return (
    <svg width={size} height={size} viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round">
      <rect width="5" height="5" x="3" y="3" rx="1" />
      <rect width="5" height="5" x="16" y="3" rx="1" />
      <rect width="5" height="5" x="3" y="16" rx="1" />
      <path d="M21 16h-3a2 2 0 0 0-2 2v3" />
      <path d="M21 21v.01" />
      <path d="M12 7v3a2 2 0 0 1-2 2H7" />
      <path d="M3 12h.01" />
      <path d="M12 3h.01" />
      <path d="M12 16v.01" />
      <path d="M16 12h1" />
      <path d="M21 12v.01" />
      <path d="M12 21v-1" />
    </svg>
  );
}

function ShieldIcon({ size = 18 }: { size?: number }) {
  return (
    <svg width={size} height={size} viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round">
      <path d="M12 22s8-4 8-10V5l-8-3-8 3v7c0 6 8 10 8 10z" />
    </svg>
  );
}

function GearIcon({ size = 18 }: { size?: number }) {
  return (
    <svg width={size} height={size} viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round">
      <circle cx="12" cy="12" r="3" />
      <path d="M19.4 15a1.65 1.65 0 0 0 .33 1.82l.06.06a2 2 0 1 1-2.83 2.83l-.06-.06a1.65 1.65 0 0 0-1.82-.33 1.65 1.65 0 0 0-1 1.51V21a2 2 0 1 1-4 0v-.09A1.65 1.65 0 0 0 9 19.4a1.65 1.65 0 0 0-1.82.33l-.06.06a2 2 0 1 1-2.83-2.83l.06-.06a1.65 1.65 0 0 0 .33-1.82 1.65 1.65 0 0 0-1.51-1H3a2 2 0 1 1 0-4h.09A1.65 1.65 0 0 0 4.6 9a1.65 1.65 0 0 0-.33-1.82l-.06-.06a2 2 0 1 1 2.83-2.83l.06.06a1.65 1.65 0 0 0 1.82.33H9a1.65 1.65 0 0 0 1-1.51V3a2 2 0 1 1 4 0v.09a1.65 1.65 0 0 0 1 1.51 1.65 1.65 0 0 0 1.82-.33l.06-.06a2 2 0 1 1 2.83 2.83l-.06.06a1.65 1.65 0 0 0-.33 1.82V9a1.65 1.65 0 0 0 1.51 1H21a2 2 0 1 1 0 4h-.09a1.65 1.65 0 0 0-1.51 1Z" />
    </svg>
  );
}

function RefreshIcon({ size = 15 }: { size?: number }) {
  return (
    <svg width={size} height={size} viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2.1" strokeLinecap="round" strokeLinejoin="round">
      <path d="M21 12a9 9 0 1 1-9-9c2.52 0 4.93 1 6.74 2.74L21 8" />
      <path d="M21 3v5h-5" />
    </svg>
  );
}

function App() {
  const [hydrated, setHydrated] = useState(false);
  const [activeTab, setActiveTab] = useState<TabId>("home");
  const [language, setLanguage] = useState<LanguagePref>("auto");
  const [theme, setTheme] = useState<ThemePref>("auto");
  const [port, setPort] = useState("49000");
  const [outputDevices, setOutputDevices] = useState<string[]>([]);
  const [selectedDevice, setSelectedDevice] = useState("");
  const [networkInterfaces, setNetworkInterfaces] = useState<NetworkInterfaceInfo[]>([]);
  const [selectedInterface, setSelectedInterface] = useState("");
  const [hostInfo, setHostInfo] = useState<HostInfo>({ hostId: "", hostName: "" });
  const [refreshingInterfaces, setRefreshingInterfaces] = useState(false);
  const [qrDataUrl, setQrDataUrl] = useState<string | null>(null);
  const [copiedCode, setCopiedCode] = useState(false);
  const [secureMode, setSecureMode] = useState(true);
  const [pairCode, setPairCode] = useState(() => generatePairCode());
  const [jitterStartupPackets, setJitterStartupPackets] = useState("4");
  const [jitterMaxPendingPackets, setJitterMaxPendingPackets] = useState("32");
  const [maxBufferMs, setMaxBufferMs] = useState("300");
  const [gainPercent, setGainPercent] = useState(100);
  const [autoStartReceiver, setAutoStartReceiver] = useState(false);
  const [closeToTray, setCloseToTray] = useState(true);
  const [startMinimized, setStartMinimized] = useState(false);
  const [autostartEnabled, setAutostartEnabled] = useState(false);
  const [status, setStatus] = useState<ReceiverStatus>(defaultStatus);
  const [firewallStatus, setFirewallStatus] = useState<FirewallStatus | null>(null);
  const [checkingFirewall, setCheckingFirewall] = useState(false);
  const [configuringFirewall, setConfiguringFirewall] = useState(false);
  const [firewallError, setFirewallError] = useState<string | null>(null);
  const firewallReqIdRef = useRef(0);
  const [virtualAudio, setVirtualAudio] = useState<VirtualAudioStatus | null>(null);
  const [installingVbCable, setInstallingVbCable] = useState(false);
  const [vbCableNotice, setVbCableNotice] = useState<string | null>(null);
  const [vbCableDefaultWarn, setVbCableDefaultWarn] = useState(false);
  const [refreshingDevices, setRefreshingDevices] = useState(false);
  const [appVersion, setAppVersion] = useState("");
  const [isPortable, setIsPortable] = useState(false);
  const [isStoreBuild, setIsStoreBuild] = useState(false);
  const [availableUpdate, setAvailableUpdate] = useState<Update | null>(null);
  const [checkingUpdate, setCheckingUpdate] = useState(false);
  const [installingUpdate, setInstallingUpdate] = useState(false);
  const [updateMessage, setUpdateMessage] = useState<string | null>(null);
  const [updateProgress, setUpdateProgress] = useState<number | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const updateCheckedOnBoot = useRef(false);
  const autoStartTriggered = useRef(false);

  const t = useMemo(() => getTranslations(language), [language]);

  const selectedInterfaceInfo = useMemo(() => {
    if (!selectedInterface) return null;
    return (
      networkInterfaces.find((iface) => iface.name === selectedInterface) ??
      networkInterfaces.find(
        (iface) => iface.name.toLowerCase() === selectedInterface.toLowerCase(),
      ) ??
      null
    );
  }, [networkInterfaces, selectedInterface]);

  // Sync theme attribute with preference + OS prefers-color-scheme
  useEffect(() => {
    const applyTheme = () => {
      const resolved =
        theme === "dark" || theme === "light"
          ? theme
          : window.matchMedia("(prefers-color-scheme: dark)").matches
            ? "dark"
            : "light";
      document.documentElement.dataset.theme = resolved;
    };
    applyTheme();
    if (theme === "auto") {
      const media = window.matchMedia("(prefers-color-scheme: dark)");
      media.addEventListener("change", applyTheme);
      return () => media.removeEventListener("change", applyTheme);
    }
    return undefined;
  }, [theme]);

  const parsedPort = useMemo(() => Number(port), [port]);
  const discoveryPort = useMemo(() => parsedPort + 1, [parsedPort]);
  const parsedJitterStartupPackets = useMemo(
    () => Number(jitterStartupPackets),
    [jitterStartupPackets],
  );
  const parsedJitterMaxPendingPackets = useMemo(
    () => Number(jitterMaxPendingPackets),
    [jitterMaxPendingPackets],
  );
  const parsedMaxBufferMs = useMemo(() => Number(maxBufferMs), [maxBufferMs]);
  const parsedMaxBufferSamples = useMemo(
    () => Math.round((receiverSampleRate * parsedMaxBufferMs) / 1000),
    [parsedMaxBufferMs],
  );

  // Render identity-based QR code automatically when on Pair QR tab
  useEffect(() => {
    if (
      activeTab !== "pair" ||
      !hostInfo.hostId ||
      !Number.isInteger(parsedPort) ||
      parsedPort < 1 ||
      parsedPort > 65534
    ) {
      setQrDataUrl(null);
      return;
    }
    let cancelled = false;
    const params = new URLSearchParams({
      id: hostInfo.hostId,
      name: hostInfo.hostName || "micOwireless Desktop",
      port: String(parsedPort),
      code: pairCode.trim(),
      secure: secureMode ? "1" : "0",
    });
    const uri = `micowireless://pair?${params.toString()}`;
    void QRCode.toDataURL(uri, {
      width: 240,
      margin: 2,
      color: { dark: "#0e1014", light: "#ffffff" },
    })
      .then((url) => {
        if (!cancelled) {
          setQrDataUrl(url);
        }
      })
      .catch(() => {
        if (!cancelled) {
          setQrDataUrl(null);
        }
      });
    return () => {
      cancelled = true;
    };
  }, [activeTab, parsedPort, pairCode, secureMode, hostInfo]);

  const selectedDeviceLabel = useMemo(() => {
    if (!selectedDevice) {
      return t.defaultSystemOutput;
    }
    return selectedDevice;
  }, [selectedDevice, t.defaultSystemOutput]);

  const selectedIsVirtual = useMemo(() => {
    const target = selectedDevice || virtualAudio?.defaultOutputDevice || "";
    return target ? isVirtualDeviceName(target) : false;
  }, [selectedDevice, virtualAudio?.defaultOutputDevice]);

  const checkForUpdates = useCallback(
    async (silent: boolean) => {
      if (isStoreBuild) {
        return;
      }
      setCheckingUpdate(true);
      if (!silent) {
        setUpdateMessage(null);
      }
      try {
        const update = await check();
        if (update) {
          setAvailableUpdate(update);
          setUpdateMessage(t.updateAvailableMsg(update.version));
        } else {
          setAvailableUpdate(null);
          if (!silent) {
            setUpdateMessage(t.upToDate);
          }
        }
      } catch (err) {
        if (!silent) {
          setUpdateMessage(t.updateCheckFailed(String(err)));
        }
      } finally {
        setCheckingUpdate(false);
      }
    },
    [t, isStoreBuild],
  );

  const handleInstallUpdate = async () => {
    if (!availableUpdate) {
      return;
    }
    if (isPortable) {
      await openUrl("https://github.com/pimentelleo/micOwireless/releases/latest");
      return;
    }
    setError(null);
    setInstallingUpdate(true);
    setUpdateProgress(0);
    setUpdateMessage(t.downloadingUpdate(availableUpdate.version));
    try {
      if (status.running) {
        await invoke("stop_receiver");
      }
      let downloaded = 0;
      let total = 0;
      await availableUpdate.downloadAndInstall((event) => {
        if (event.event === "Started") {
          total = event.data.contentLength ?? 0;
          downloaded = 0;
          setUpdateProgress(0);
        } else if (event.event === "Progress") {
          downloaded += event.data.chunkLength;
          if (total > 0) {
            setUpdateProgress(Math.min(100, Math.round((downloaded / total) * 100)));
          }
        } else if (event.event === "Finished") {
          setUpdateProgress(100);
          setUpdateMessage(t.installingUpdate);
        }
      });
      await invoke("prepare_for_exit");
      await relaunch();
    } catch (err) {
      setUpdateMessage(t.updateFailed(String(err)));
      setInstallingUpdate(false);
      setUpdateProgress(null);
    }
  };

  const refreshDevices = useCallback(
    async (showNotice = false) => {
      setRefreshingDevices(true);
      try {
        const [devices, vAudio] = await Promise.all([
          invoke<string[]>("list_output_devices"),
          invoke<VirtualAudioStatus>("check_virtual_audio"),
        ]);
        setOutputDevices(devices);
        setVirtualAudio(vAudio);
        setSelectedDevice((current) => {
          if (current && devices.includes(current)) {
            return current;
          }
          if (vAudio.recommendedDevice && devices.includes(vAudio.recommendedDevice)) {
            return vAudio.recommendedDevice;
          }
          return devices[0] ?? "";
        });
        if (showNotice) {
          setNotice(t.noticeDevicesRefreshed);
        }
      } catch (err) {
        setError(String(err));
      } finally {
        setRefreshingDevices(false);
      }
    },
    [t.noticeDevicesRefreshed],
  );

  const refreshInterfaces = useCallback(
    async (showNotice = false) => {
      setRefreshingInterfaces(true);
      try {
        const ifaces = await invoke<NetworkInterfaceInfo[]>("list_network_interfaces");
        setNetworkInterfaces(ifaces);
        if (showNotice) {
          setNotice(t.noticeInterfacesRefreshed);
        }
      } catch (err) {
        setError(String(err));
      } finally {
        setRefreshingInterfaces(false);
      }
    },
    [t.noticeInterfacesRefreshed],
  );

  const startReceiverWithConfig = useCallback(
    async (cfg: {
      port: number;
      deviceName: string;
      selectedInterface: string;
      secureMode: boolean;
      pairCode: string;
      jitterStartupPackets: number;
      jitterMaxPendingPackets: number;
      maxBufferMs: number;
    }) => {
      const tr = getTranslations(language);
      if (!Number.isInteger(cfg.port) || cfg.port < 1 || cfg.port > 65534) {
        setError(tr.errInvalidPort);
        return false;
      }
      if (cfg.secureMode && cfg.pairCode.trim().length < 6) {
        setError(tr.errPairCodeLen);
        return false;
      }
      if (
        !Number.isInteger(cfg.jitterStartupPackets) ||
        cfg.jitterStartupPackets < 1 ||
        cfg.jitterStartupPackets > 24
      ) {
        setError(tr.errJitterStartupRange);
        return false;
      }
      if (
        !Number.isInteger(cfg.jitterMaxPendingPackets) ||
        cfg.jitterMaxPendingPackets < 4 ||
        cfg.jitterMaxPendingPackets > 256
      ) {
        setError(tr.errJitterMaxPendingRange);
        return false;
      }
      if (cfg.jitterStartupPackets > cfg.jitterMaxPendingPackets) {
        setError(tr.errJitterOrder);
        return false;
      }
      if (!Number.isFinite(cfg.maxBufferMs) || cfg.maxBufferMs < 100 || cfg.maxBufferMs > 10000) {
        setError(tr.errBufferRange);
        return false;
      }

      setError(null);
      try {
        await invoke("start_receiver", {
          port: cfg.port,
          deviceName: cfg.deviceName || null,
          selectedInterface: cfg.selectedInterface || null,
          secureMode: cfg.secureMode,
          pairCode: cfg.secureMode ? cfg.pairCode.trim() : null,
          receiverTuning: {
            jitterStartupPackets: cfg.jitterStartupPackets,
            jitterMaxPendingPackets: cfg.jitterMaxPendingPackets,
            maxBufferSamples: Math.round((receiverSampleRate * cfg.maxBufferMs) / 1000),
          },
        });
        setNotice(
          tr.noticeReceiverOnline(
            cfg.port,
            cfg.jitterStartupPackets,
            cfg.jitterMaxPendingPackets,
            cfg.maxBufferMs,
            cfg.port + 1,
          ),
        );
        return true;
      } catch (err) {
        setError(String(err));
        return false;
      }
    },
    [language],
  );

  useEffect(() => {
    const bootstrap = async () => {
      let loadedStoreBuild = false;
      try {
        const [loaded, devices, ifaces, host, vAudio, autostart, version, portable, storeBuild, currentStatus] =
          await Promise.all([
            invoke<DesktopSettings>("load_settings"),
            invoke<string[]>("list_output_devices"),
            invoke<NetworkInterfaceInfo[]>("list_network_interfaces"),
            invoke<HostInfo>("get_host_info").catch(() => ({ hostId: "", hostName: "" })),
            invoke<VirtualAudioStatus>("check_virtual_audio"),
            invoke<boolean>("get_autostart").catch(() => false),
            getVersion().catch(() => ""),
            invoke<boolean>("is_portable_mode").catch(() => false),
            invoke<boolean>("is_store_build").catch(() => false),
            invoke<ReceiverStatus>("receiver_status").catch(() => defaultStatus),
          ]);
        loadedStoreBuild = storeBuild;

        setLanguage(loaded.language ?? "auto");
        setTheme(loaded.theme ?? "auto");
        setPort(String(loaded.port));
        setSelectedInterface(loaded.selectedInterface ?? "");
        setHostInfo({
          hostId: host.hostId || loaded.hostId || "",
          hostName: host.hostName || "",
        });
        setSecureMode(loaded.secureMode);
        setPairCode(loaded.pairCode || generatePairCode());
        setJitterStartupPackets(String(loaded.jitterStartupPackets));
        setJitterMaxPendingPackets(String(loaded.jitterMaxPendingPackets));
        setMaxBufferMs(String(loaded.maxBufferMs));
        setGainPercent(loaded.gainPercent);
        setAutoStartReceiver(loaded.autoStartReceiver);
        setCloseToTray(loaded.closeToTray);
        setStartMinimized(loaded.startMinimized);
        setAutostartEnabled(autostart);
        setOutputDevices(devices);
        setNetworkInterfaces(ifaces);
        setVirtualAudio(vAudio);
        setAppVersion(version);
        setIsPortable(portable);
        setIsStoreBuild(storeBuild);
        setStatus(currentStatus);

        const initialDevice =
          loaded.selectedDevice && devices.includes(loaded.selectedDevice)
            ? loaded.selectedDevice
            : vAudio.recommendedDevice && devices.includes(vAudio.recommendedDevice)
              ? vAudio.recommendedDevice
              : (devices[0] ?? "");
        setSelectedDevice(initialDevice);
        setHydrated(true);

        if (loaded.autoStartReceiver && !currentStatus.running && !autoStartTriggered.current) {
          autoStartTriggered.current = true;
          const tr = getTranslations(loaded.language ?? "auto");
          try {
            await invoke("start_receiver", {
              port: loaded.port,
              deviceName: initialDevice || null,
              selectedInterface: loaded.selectedInterface || null,
              secureMode: loaded.secureMode,
              pairCode: loaded.secureMode ? loaded.pairCode.trim() : null,
              receiverTuning: {
                jitterStartupPackets: loaded.jitterStartupPackets,
                jitterMaxPendingPackets: loaded.jitterMaxPendingPackets,
                maxBufferSamples: Math.round((receiverSampleRate * loaded.maxBufferMs) / 1000),
              },
            });
            setNotice(
              tr.noticeReceiverOnline(
                loaded.port,
                loaded.jitterStartupPackets,
                loaded.jitterMaxPendingPackets,
                loaded.maxBufferMs,
                loaded.port + 1,
              ),
            );
          } catch (err) {
            setError(String(err));
          }
        }
      } catch (err) {
        setError(String(err));
        setHydrated(true);
      }

      if (!loadedStoreBuild && !updateCheckedOnBoot.current) {
        updateCheckedOnBoot.current = true;
        void checkForUpdates(true);
      }
    };

    void bootstrap();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  useEffect(() => {
    const updateStatus = async () => {
      try {
        const current = await invoke<ReceiverStatus>("receiver_status");
        setStatus(current);
      } catch (err) {
        setError(String(err));
      }
    };
    const intervalMs = status.running ? 80 : 500;
    const timer = window.setInterval(() => void updateStatus(), intervalMs);
    return () => window.clearInterval(timer);
  }, [status.running]);

  useEffect(() => {
    if (!hydrated) {
      return;
    }
    const timer = window.setTimeout(() => {
      const safePort =
        Number.isInteger(parsedPort) && parsedPort >= 1 && parsedPort <= 65534 ? parsedPort : 49000;
      const safeStartup =
        Number.isInteger(parsedJitterStartupPackets) &&
        parsedJitterStartupPackets >= 1 &&
        parsedJitterStartupPackets <= 24
          ? parsedJitterStartupPackets
          : 4;
      const safePending =
        Number.isInteger(parsedJitterMaxPendingPackets) &&
        parsedJitterMaxPendingPackets >= 4 &&
        parsedJitterMaxPendingPackets <= 256
          ? parsedJitterMaxPendingPackets
          : 32;
      const safeBuffer =
        Number.isFinite(parsedMaxBufferMs) && parsedMaxBufferMs >= 100 && parsedMaxBufferMs <= 10000
          ? Math.round(parsedMaxBufferMs)
          : 300;
      const payload: DesktopSettings = {
        port: safePort,
        selectedDevice,
        selectedInterface,
        hostId: hostInfo.hostId,
        secureMode,
        pairCode: pairCode.trim(),
        jitterStartupPackets: Math.min(safeStartup, safePending),
        jitterMaxPendingPackets: safePending,
        maxBufferMs: safeBuffer,
        gainPercent,
        autoStartReceiver,
        closeToTray,
        startMinimized,
        language,
        theme,
      };
      void invoke("save_settings", { settings: payload }).catch(() => {
        // Ignore transient save errors during typing
      });
    }, 300);
    return () => window.clearTimeout(timer);
  }, [
    hydrated,
    parsedPort,
    selectedDevice,
    selectedInterface,
    hostInfo.hostId,
    secureMode,
    pairCode,
    parsedJitterStartupPackets,
    parsedJitterMaxPendingPackets,
    parsedMaxBufferMs,
    gainPercent,
    autoStartReceiver,
    closeToTray,
    startMinimized,
    language,
    theme,
  ]);

  const checkFirewall = async (targetPort: number) => {
    if (!Number.isInteger(targetPort) || targetPort < 1 || targetPort > 65534) {
      return;
    }
    const reqId = ++firewallReqIdRef.current;
    setCheckingFirewall(true);
    setFirewallError(null);
    try {
      const result = await invoke<FirewallStatus>("check_firewall_status", {
        port: targetPort,
      });
      if (reqId === firewallReqIdRef.current) {
        setFirewallStatus(result);
      }
    } catch (err) {
      if (reqId === firewallReqIdRef.current) {
        setFirewallError(String(err));
      }
    } finally {
      if (reqId === firewallReqIdRef.current) {
        setCheckingFirewall(false);
      }
    }
  };

  const handleConfigureFirewall = async () => {
    if (!Number.isInteger(parsedPort) || parsedPort < 1 || parsedPort > 65534) {
      setError(t.errInvalidPort);
      return;
    }
    const reqId = ++firewallReqIdRef.current;
    setError(null);
    setFirewallError(null);
    setCheckingFirewall(false);
    setConfiguringFirewall(true);
    try {
      const result = await invoke<FirewallStatus>("configure_windows_firewall", {
        port: parsedPort,
      });
      if (reqId === firewallReqIdRef.current) {
        setFirewallStatus(result);
        setNotice(t.fwUpdatedNotice(parsedPort, discoveryPort));
      }
    } catch (err) {
      if (reqId === firewallReqIdRef.current) {
        setFirewallError(String(err));
      }
    } finally {
      if (reqId === firewallReqIdRef.current) {
        setConfiguringFirewall(false);
      }
    }
  };

  useEffect(() => {
    if (!Number.isInteger(parsedPort) || parsedPort < 1 || parsedPort > 65534) {
      return;
    }
    const timeout = window.setTimeout(() => {
      void checkFirewall(parsedPort);
    }, 350);
    return () => window.clearTimeout(timeout);
  }, [parsedPort]);

  const handleInstallVbCable = async () => {
    if (isStoreBuild) {
      await openUrl("https://vb-audio.com/Cable/");
      return;
    }
    setError(null);
    setVbCableNotice(null);
    setInstallingVbCable(true);
    try {
      const result = await invoke<VbCableInstallResult>("install_vb_cable");
      setVirtualAudio(result.virtualAudio);
      setVbCableDefaultWarn(result.defaultChangedToVirtual || result.virtualAudio.defaultIsVirtual);
      setVbCableNotice(
        result.defaultChangedToVirtual ? t.vbCableInstalledDefaultWarn : t.vbCableInstalledNotice,
      );
      const devices = await invoke<string[]>("list_output_devices");
      setOutputDevices(devices);
      if (result.virtualAudio.recommendedDevice && devices.includes(result.virtualAudio.recommendedDevice)) {
        setSelectedDevice(result.virtualAudio.recommendedDevice);
      }
    } catch (err) {
      setError(String(err));
    } finally {
      setInstallingVbCable(false);
    }
  };

  const handleOpenSoundSettings = async () => {
    try {
      await invoke("open_windows_sound_settings");
    } catch (err) {
      setError(String(err));
    }
  };

  const handleOpenStartupSettings = async () => {
    try {
      await invoke("open_windows_startup_settings");
    } catch (err) {
      setError(String(err));
    }
  };

  const handleCopyPairCode = async () => {
    try {
      await navigator.clipboard.writeText(pairCode.trim());
      setCopiedCode(true);
      window.setTimeout(() => setCopiedCode(false), 1600);
    } catch {
      // Ignore clipboard failure
    }
  };

  const handleToggleReceiver = async () => {
    if (status.running) {
      setError(null);
      try {
        await invoke("stop_receiver");
        setNotice(t.noticeReceiverStopped);
      } catch (err) {
        setError(String(err));
      }
      return;
    }
    await startReceiverWithConfig({
      port: parsedPort,
      deviceName: selectedDevice,
      selectedInterface,
      secureMode,
      pairCode,
      jitterStartupPackets: parsedJitterStartupPackets,
      jitterMaxPendingPackets: parsedJitterMaxPendingPackets,
      maxBufferMs: parsedMaxBufferMs,
    });
  };

  const handleToggleMute = async () => {
    setError(null);
    try {
      const next = await invoke<boolean>("set_muted", { muted: !status.muted });
      setStatus((prev) => ({
        ...prev,
        muted: next,
        audioLevel: next ? 0 : prev.audioLevel,
      }));
    } catch (err) {
      setError(String(err));
    }
  };

  const handleGainChange = (value: number) => {
    const clamped = Math.max(0, Math.min(200, Math.round(value)));
    setGainPercent(clamped);
    void invoke("set_gain", { gainPercent: clamped }).catch(() => {
      // Ignored during rapid dragging
    });
  };

  const handleAutostartToggle = async (checked: boolean) => {
    setError(null);
    try {
      const actual = await invoke<boolean>("set_autostart", { enabled: checked });
      setAutostartEnabled(actual);
    } catch (err) {
      setError(String(err));
    }
  };

  const isLiveConnected = status.running && Boolean(status.connectedPhone?.connected) && !status.muted;
  const settingsHasAlert =
    (virtualAudio !== null && (!virtualAudio.hasVirtualDevice || virtualAudio.defaultIsVirtual || vbCableDefaultWarn)) ||
    (!isStoreBuild && availableUpdate !== null);
  const diagnosticsHasAlert =
    firewallStatus !== null && (firewallStatus.status === "blocked" || firewallStatus.status === "warning");

  const effectiveLevel = status.running && !status.muted ? Math.min(1, Math.max(0, status.audioLevel)) : 0;
  const litLedCount = Math.round(effectiveLevel * LED_SEGMENTS);
  const dbText = status.muted ? t.mutedChip : formatDb(effectiveLevel, status.running, status.muted);

  const topbarLedClass = !status.running
    ? ""
    : status.muted || !status.connectedPhone?.connected
      ? "is-warn"
      : "is-live";

  const topbarCodec = status.connectedPhone
    ? status.connectedPhone.codec === "opus"
      ? "OPUS 64k"
      : "PCM16"
    : "OPUS 64k";
  const topbarRate = status.connectedPhone
    ? `${status.connectedPhone.sampleRate / 1000} kHz`
    : "48 kHz";

  const activeInterfaceText = status.activeBindIp
    ? status.activeBindInterface
      ? `${status.activeBindInterface} [${status.activeBindIp}]`
      : status.activeBindIp
    : selectedInterfaceInfo
      ? `${selectedInterfaceInfo.name} [${selectedInterfaceInfo.ip}]`
      : t.networkInterfaceAuto;

  const channelHeadline = !status.running
    ? t.idle
    : status.connectedPhone?.connected
      ? status.connectedPhone.deviceName || t.phoneGenericName
      : t.waiting;

  const channelSubtitle = `${selectedDeviceLabel} · ${activeInterfaceText}`;

  const onAirButtonClass = !status.running
    ? "on-air-btn"
    : status.muted
      ? "on-air-btn is-muted"
      : "on-air-btn is-live";

  const onAirButtonLabel = !status.running
    ? t.startReceiver
    : status.muted
      ? t.mutedChip
      : isLiveConnected
        ? t.onAir
        : t.stopReceiver;

  return (
    <div className="studio-shell">
      {/* Slim Studio Status Bar */}
      <header className="studio-topbar">
        <div className="topbar-brand">
          <span className={`status-led ${topbarLedClass}`} />
          <h1>micOwireless</h1>
          <span className="mono-badge">{t.studioBadge}</span>
          {isStoreBuild ? <span className="mono-badge badge-ok">{t.storeBadge}</span> : null}
          {isPortable ? <span className="mono-badge badge-warn">{t.portableBadge}</span> : null}
        </div>
        <div className="topbar-telemetry">
          <span>{topbarCodec}</span>
          <span>{topbarRate}</span>
          <span className={status.running && status.latencyMs !== null ? "rtt-ok" : ""}>
            {status.running && status.latencyMs !== null ? `${status.latencyMs} ms` : "-- ms"}
          </span>
        </div>
      </header>

      <div className="studio-body">
        {/* Left Icon-Only Studio Rail */}
        <nav className="studio-rail" role="tablist" aria-label="Navigation">
          <button
            type="button"
            role="tab"
            aria-selected={activeTab === "home"}
            aria-label={t.tabHome}
            title={t.tabHome}
            className={`rail-btn ${activeTab === "home" ? "active" : ""}`}
            onClick={() => setActiveTab("home")}
          >
            <MicIcon size={18} />
          </button>

          <button
            type="button"
            role="tab"
            aria-selected={activeTab === "pair"}
            aria-label={t.tabPair}
            title={t.tabPair}
            className={`rail-btn ${activeTab === "pair" ? "active" : ""}`}
            onClick={() => setActiveTab("pair")}
          >
            <QrIcon size={18} />
          </button>

          <button
            type="button"
            role="tab"
            aria-selected={activeTab === "diagnostics"}
            aria-label={t.tabDiagnostics}
            title={t.tabDiagnostics}
            className={`rail-btn ${activeTab === "diagnostics" ? "active" : ""}`}
            onClick={() => setActiveTab("diagnostics")}
          >
            <ShieldIcon size={18} />
            {diagnosticsHasAlert ? <span className="rail-dot" /> : null}
          </button>

          <button
            type="button"
            role="tab"
            aria-selected={activeTab === "settings"}
            aria-label={t.tabSettings}
            title={t.tabSettings}
            className={`rail-btn rail-bottom ${activeTab === "settings" ? "active" : ""}`}
            onClick={() => setActiveTab("settings")}
          >
            <GearIcon size={18} />
            {settingsHasAlert ? <span className="rail-dot" /> : null}
          </button>
        </nav>

        {/* Scrollable Studio Stage */}
        <main className="studio-main">
          <div className="studio-stage">
            {!isStoreBuild && availableUpdate ? (
              <div className="studio-strip is-update">
                <div className="studio-strip-text">
                  <strong>{t.updateAvailableTitle(availableUpdate.version)}</strong>
                  {updateProgress !== null ? ` · ${updateProgress}%` : ""}
                </div>
                <div className="studio-strip-actions">
                  <button
                    className="primary compact-btn"
                    type="button"
                    onClick={() => void handleInstallUpdate()}
                    disabled={installingUpdate}
                  >
                    {installingUpdate
                      ? updateProgress !== null
                        ? t.updatingPercent(updateProgress)
                        : t.updatingGeneric
                      : isPortable
                        ? t.openReleasePage
                        : t.installUpdate}
                  </button>
                  <button
                    type="button"
                    className="compact-btn"
                    onClick={() => {
                      setAvailableUpdate(null);
                      setUpdateMessage(null);
                      setUpdateProgress(null);
                    }}
                    disabled={installingUpdate}
                  >
                    {t.later}
                  </button>
                </div>
              </div>
            ) : null}

            {/* HOME: STUDIO CHANNEL CONSOLE (Option 1 Mockup) */}
            {activeTab === "home" ? (
              <>
                {virtualAudio !== null &&
                (!virtualAudio.hasVirtualDevice || virtualAudio.defaultIsVirtual || vbCableDefaultWarn) ? (
                  <div className="studio-strip">
                    <span className="studio-strip-text">
                      <strong>
                        {virtualAudio.defaultIsVirtual || vbCableDefaultWarn
                          ? t.virtualMicDefaultWarn
                          : t.virtualMicMissing}
                      </strong>
                      {" · "}
                      {virtualAudio.defaultIsVirtual || vbCableDefaultWarn
                        ? virtualAudio.defaultOutputDevice ?? ""
                        : t.virtualMicTitle}
                    </span>
                    <div className="studio-strip-actions">
                      {virtualAudio.defaultIsVirtual || vbCableDefaultWarn ? (
                        <button
                          type="button"
                          className="compact-btn primary"
                          onClick={() => void handleOpenSoundSettings()}
                        >
                          {t.openSoundSettings}
                        </button>
                      ) : (
                        <button
                          type="button"
                          className="compact-btn primary"
                          onClick={() => void handleInstallVbCable()}
                          disabled={installingVbCable}
                        >
                          {isStoreBuild
                            ? t.openVbCablePage
                            : installingVbCable
                              ? t.installingVbCable
                              : t.installVbCable}
                        </button>
                      )}
                    </div>
                  </div>
                ) : null}

                {diagnosticsHasAlert ? (
                  <div className="studio-strip">
                    <span className="studio-strip-text">
                      <strong>
                        {t.firewallTitle}:{" "}
                        {firewallStatus?.status === "blocked" ? t.fwBlocked : t.fwNeedsRule}
                      </strong>
                      {" · "}UDP {Number.isFinite(parsedPort) ? parsedPort : "-"}/
                      {Number.isFinite(discoveryPort) ? discoveryPort : "-"}
                    </span>
                    <div className="studio-strip-actions">
                      <button
                        type="button"
                        className="compact-btn primary"
                        onClick={() => void handleConfigureFirewall()}
                        disabled={configuringFirewall}
                      >
                        {configuringFirewall ? t.fwWaitingUac : t.fwAllowAdmin}
                      </button>
                    </div>
                  </div>
                ) : null}

                {/* Row 1: Unboxed Channel Header directly on canvas */}
                <header className="channel-header-unboxed">
                  <div className="channel-meta">
                    <div className="mono-label">{t.channelLabel}</div>
                    <h2 className="channel-title">{channelHeadline}</h2>
                    <p className="channel-sub" title={channelSubtitle}>
                      {channelSubtitle}
                    </p>
                  </div>
                  <div className="channel-actions">
                    <button
                      type="button"
                      className={onAirButtonClass}
                      onClick={() => void handleToggleReceiver()}
                      title={status.running ? t.stopReceiver : t.startReceiver}
                    >
                      {status.running && status.muted ? (
                        <MicOffIcon size={16} />
                      ) : (
                        <MicIcon size={16} />
                      )}
                      <span>{onAirButtonLabel}</span>
                    </button>
                    <button
                      type="button"
                      className={`mute-icon-btn ${status.muted ? "is-muted" : ""}`}
                      onClick={() => void handleToggleMute()}
                      disabled={!status.running}
                      title={status.muted ? t.unmute : t.mute}
                      aria-label={status.muted ? t.unmute : t.mute}
                    >
                      {status.muted ? <MicOffIcon size={16} /> : <MicIcon size={16} />}
                    </button>
                  </div>
                </header>

                {/* Row 2: Single Studio LED VU Meter & Gain Rack Card */}
                <section className="studio-meter-card">
                  <div className="meter-top-row">
                    <span className="mono-label">{t.inputLevelCode}</span>
                    <span className="db-readout">{dbText}</span>
                  </div>
                  <div className="led-row" aria-label={t.micLevelLabel}>
                    {Array.from({ length: LED_SEGMENTS }, (_, idx) => {
                      const lit = idx < litLedCount;
                      const zone = idx < 13 ? "lit-green" : idx < 17 ? "lit-amber" : "lit-red";
                      return <div key={idx} className={`led-seg ${lit ? zone : ""}`} />;
                    })}
                  </div>
                  <div className="led-scale">
                    <span>-48</span>
                    <span>-24</span>
                    <span>-12</span>
                    <span>-6</span>
                    <span>0 dB</span>
                  </div>

                  <div className="gain-row">
                    <span className="mono-label">{t.gainCode}</span>
                    <input
                      id="gain-slider"
                      className="gain-slider"
                      type="range"
                      min={0}
                      max={200}
                      step={5}
                      value={gainPercent}
                      style={{ "--gain-pct": `${gainPercent / 2}%` } as CSSProperties}
                      onChange={(event) => handleGainChange(Number(event.currentTarget.value))}
                      aria-label={t.gainLabel}
                    />
                    <button
                      type="button"
                      className="gain-val-btn"
                      onClick={() => handleGainChange(100)}
                      disabled={gainPercent === 100}
                      title="100%"
                    >
                      {gainPercent}%
                    </button>
                  </div>

                  {status.lastError ? <p className="error">{status.lastError}</p> : null}
                  {error ? <p className="error">{error}</p> : null}
                </section>

                {/* Row 3: 2-Column Compact Routing Grid */}
                <section className="routing-grid">
                  <div
                    className="routing-card"
                    title={
                      outputDevices.length > 0 && !selectedIsVirtual
                        ? `${t.speakerWarnTitle}: ${t.speakerWarnBody}`
                        : selectedDeviceLabel
                    }
                  >
                    <div className="routing-card-top">
                      <span className="mono-label">{t.virtualOutputCode}</span>
                      <div style={{ display: "flex", alignItems: "center", gap: 6 }}>
                        {outputDevices.length > 0 && !selectedIsVirtual ? (
                          <span
                            className="routing-warn-dot"
                            title={`${t.speakerWarnTitle}: ${t.speakerWarnBody}`}
                          />
                        ) : null}
                        <button
                          type="button"
                          className="routing-refresh-btn"
                          onClick={() => void refreshDevices(true)}
                          disabled={refreshingDevices || status.running}
                          title={t.refreshDevices}
                          aria-label={t.refreshDevices}
                        >
                          <RefreshIcon size={13} />
                        </button>
                      </div>
                    </div>
                    <select
                      id="device-select"
                      className="routing-select"
                      value={selectedDevice}
                      onChange={(event) => setSelectedDevice(event.currentTarget.value)}
                      disabled={status.running}
                      aria-label={t.outputDeviceLabel}
                    >
                      {outputDevices.length === 0 ? (
                        <option value="">{t.defaultSystemOutput}</option>
                      ) : (
                        outputDevices.map((device) => (
                          <option key={device} value={device}>
                            {device}
                          </option>
                        ))
                      )}
                    </select>
                  </div>

                  <div className="routing-card" title={t.networkInterfaceHint}>
                    <div className="routing-card-top">
                      <span className="mono-label">{t.networkInterfaceCode}</span>
                      <button
                        type="button"
                        className="routing-refresh-btn"
                        onClick={() => void refreshInterfaces(true)}
                        disabled={refreshingInterfaces || status.running}
                        title={t.refreshInterfaces}
                        aria-label={t.refreshInterfaces}
                      >
                        <RefreshIcon size={13} />
                      </button>
                    </div>
                    <select
                      id="interface-select"
                      className="routing-select"
                      value={selectedInterface}
                      onChange={(event) => setSelectedInterface(event.currentTarget.value)}
                      disabled={status.running}
                      aria-label={t.networkInterfaceLabel}
                      title={t.networkInterfaceHint}
                    >
                      <option value="">{t.networkInterfaceAuto}</option>
                      {networkInterfaces.map((iface) => (
                        <option key={`${iface.name}-${iface.ip}`} value={iface.name}>
                          {iface.name} [{iface.ip}]
                        </option>
                      ))}
                      {selectedInterface && !selectedInterfaceInfo ? (
                        <option value={selectedInterface}>
                          {t.networkInterfaceOffline(selectedInterface)}
                        </option>
                      ) : null}
                    </select>
                  </div>
                </section>
              </>
            ) : null}

            {/* PAIR QR TAB */}
            {activeTab === "pair" ? (
              <section className="studio-card">
                <div className="qr-stage">
                  <div className="mono-label">{t.pairQrTitle}</div>
                  {hostInfo.hostName ? <h2 style={{ margin: 0 }}>{hostInfo.hostName}</h2> : null}
                  <div className="chip-row" style={{ justifyContent: "center" }}>
                    <span className="chip">{secureMode ? t.encrypted : t.unencrypted}</span>
                    <span className="chip">UDP {Number.isFinite(parsedPort) ? parsedPort : "-"}</span>
                  </div>
                  {qrDataUrl ? (
                    <div className="qr-frame">
                      <img className="qr-image" src={qrDataUrl} alt="micOwireless pairing QR code" />
                    </div>
                  ) : (
                    <small>{t.errInvalidPort}</small>
                  )}
                  <small style={{ maxWidth: 420 }}>{t.pairQrSubtitle}</small>
                </div>
              </section>
            ) : null}

            {/* DIAGNOSTICS TAB */}
            {activeTab === "diagnostics" ? (
              <>
                <section className="studio-card">
                  <h2>{t.firewallTitle}</h2>
                  <div className="chip-row">
                    <span
                      className={`chip ${
                        firewallStatus?.status === "ok"
                          ? "chip-live"
                          : firewallStatus?.status === "blocked"
                            ? "chip-error"
                            : firewallStatus?.status === "warning"
                              ? "chip-warn"
                              : ""
                      }`}
                    >
                      {checkingFirewall
                        ? t.fwChecking
                        : firewallStatus?.status === "ok"
                          ? t.fwAllowed
                          : firewallStatus?.status === "blocked"
                            ? t.fwBlocked
                            : firewallStatus?.status === "warning"
                              ? t.fwNeedsRule
                              : t.fwUnknown}
                    </span>
                    <span className="chip">
                      {t.fwNetwork}: {firewallStatus?.networkCategory ?? "-"}
                    </span>
                    <span className="chip">
                      {t.fwPorts}: UDP {Number.isFinite(parsedPort) ? parsedPort : "-"} /{" "}
                      {Number.isFinite(discoveryPort) ? discoveryPort : "-"}
                    </span>
                  </div>
                  <p>
                    {firewallStatus
                      ? t.fwSummaryByReason(
                          firewallStatus.reasonCode,
                          firewallStatus.networkCategory,
                          firewallStatus.audioPort,
                          firewallStatus.discoveryPort,
                        )
                      : t.fwCheckingSummary}
                  </p>
                  <div className="button-row" style={{ marginTop: 12 }}>
                    <button
                      type="button"
                      onClick={() => void checkFirewall(parsedPort)}
                      disabled={checkingFirewall || configuringFirewall}
                    >
                      {checkingFirewall ? t.fwChecking : t.fwRecheck}
                    </button>
                    <button
                      className="primary"
                      type="button"
                      onClick={() => void handleConfigureFirewall()}
                      disabled={configuringFirewall || firewallStatus?.status === "unknown"}
                    >
                      {configuringFirewall ? t.fwWaitingUac : t.fwAllowAdmin}
                    </button>
                  </div>
                  {firewallError ? <p className="error">{firewallError}</p> : null}
                  {firewallStatus?.fixCommand ? (
                    <details className="fw-details">
                      <summary>{t.fwManualSummary}</summary>
                      <code className="code-box">{firewallStatus.fixCommand}</code>
                    </details>
                  ) : null}
                </section>

                <section className="studio-card">
                  <div className="section-header-row">
                    <h2 style={{ margin: 0 }}>{t.desktopIpsTitle}</h2>
                    <button
                      type="button"
                      className="compact-btn"
                      onClick={() => void refreshInterfaces(true)}
                      disabled={refreshingInterfaces}
                    >
                      {t.refreshInterfaces}
                    </button>
                  </div>
                  <div className="chip-row" style={{ marginTop: 10 }}>
                    {networkInterfaces.length > 0 ? (
                      networkInterfaces.map((iface) => (
                        <span key={`${iface.name}-${iface.ip}`} className="chip">
                          {iface.name} [{iface.ip}]
                        </span>
                      ))
                    ) : (
                      <small>{t.qrNoLanIp}</small>
                    )}
                  </div>
                </section>

                <section className="studio-card">
                  <h2>{t.statusTitle}</h2>
                  <div className="chip-row">
                    <span className={`chip ${isLiveConnected ? "chip-live" : ""}`}>
                      {status.running ? (status.muted ? t.mutedChip : t.live) : t.idle}
                    </span>
                    {status.latencyMs !== null ? (
                      <span className="chip">
                        {t.latencyChip}: {status.latencyMs} ms
                      </span>
                    ) : null}
                    <span className="chip">
                      {t.packetsIn}: {status.packetsReceived}
                    </span>
                    <span className="chip">
                      {t.discoveryPings}: {status.discoveryRequests}
                    </span>
                    <span className="chip">
                      {t.packetsDropped}: {status.packetsDropped}
                    </span>
                    <span className="chip">
                      {t.samplesDropped}: {status.droppedSamples}
                    </span>
                    <span className="chip">
                      {t.decryptFailures}: {status.decryptFailures}
                    </span>
                    <span className="chip">
                      {t.parseErrors}: {status.parseErrors}
                    </span>
                    {status.outputSampleRate > 0 ? (
                      <span className="chip">
                        {t.outputFormatChip}: {status.outputSampleRate / 1000} kHz ·{" "}
                        {status.outputChannels === 1 ? t.mono : `${status.outputChannels}ch`}
                      </span>
                    ) : null}
                    <span className="chip">
                      {t.jitterChip}: {jitterStartupPackets}/{jitterMaxPendingPackets}
                    </span>
                    <span className="chip">
                      {t.bufferChip}: {maxBufferMs} ms (≈{parsedMaxBufferSamples})
                    </span>
                    {status.connectedPhone ? (
                      <span className="chip">
                        {t.sessionLabel}: {status.connectedPhone.sessionId}
                      </span>
                    ) : null}
                  </div>
                  <small style={{ marginTop: 10 }}>{notice ?? t.noticeInitial}</small>
                  {status.lastError ? <p className="error">{status.lastError}</p> : null}
                  {error ? <p className="error">{error}</p> : null}
                </section>
              </>
            ) : null}

            {/* SETTINGS TAB */}
            {activeTab === "settings" ? (
              <>
                <section className="studio-card">
                  <h2>{t.appearanceTitle}</h2>
                  <div className="appearance-grid">
                    <div>
                      <label>{t.themeLabel}</label>
                      <div className="seg-group" role="group" aria-label={t.themeLabel}>
                        <button
                          type="button"
                          className={`seg-btn ${theme === "auto" ? "active" : ""}`}
                          onClick={() => setTheme("auto")}
                        >
                          {t.themeAuto}
                        </button>
                        <button
                          type="button"
                          className={`seg-btn ${theme === "light" ? "active" : ""}`}
                          onClick={() => setTheme("light")}
                        >
                          {t.themeLight}
                        </button>
                        <button
                          type="button"
                          className={`seg-btn ${theme === "dark" ? "active" : ""}`}
                          onClick={() => setTheme("dark")}
                        >
                          {t.themeDark}
                        </button>
                      </div>
                    </div>
                    <div>
                      <label>{t.languageLabel}</label>
                      <div className="seg-group" role="group" aria-label={t.languageLabel}>
                        <button
                          type="button"
                          className={`seg-btn ${language === "auto" ? "active" : ""}`}
                          onClick={() => setLanguage("auto")}
                        >
                          {t.langAuto}
                        </button>
                        <button
                          type="button"
                          className={`seg-btn ${language === "pt-BR" ? "active" : ""}`}
                          onClick={() => setLanguage("pt-BR")}
                        >
                          {t.langPt}
                        </button>
                        <button
                          type="button"
                          className={`seg-btn ${language === "en" ? "active" : ""}`}
                          onClick={() => setLanguage("en")}
                        >
                          {t.langEn}
                        </button>
                      </div>
                    </div>
                  </div>
                </section>

                <section
                  className={`studio-card ${
                    virtualAudio !== null &&
                    (!virtualAudio.hasVirtualDevice || virtualAudio.defaultIsVirtual || vbCableDefaultWarn)
                      ? "card-alert"
                      : ""
                  }`}
                >
                  <div className="section-header-row">
                    <h2 style={{ margin: 0 }}>{t.virtualMicTitle}</h2>
                    <span
                      className={`chip ${
                        virtualAudio?.defaultIsVirtual || vbCableDefaultWarn
                          ? "chip-warn"
                          : virtualAudio?.hasVirtualDevice
                            ? "chip-live"
                            : "chip-warn"
                      }`}
                    >
                      {virtualAudio?.defaultIsVirtual || vbCableDefaultWarn
                        ? t.virtualMicDefaultWarn
                        : virtualAudio?.hasVirtualDevice
                          ? t.virtualMicReady
                          : t.virtualMicMissing}
                    </span>
                  </div>

                  <p>
                    {virtualAudio?.hasVirtualDevice
                      ? t.virtualMicBodyReady(virtualAudio.detectedVirtualDevices.join(", "))
                      : t.virtualMicBodyMissing}
                  </p>

                  {(virtualAudio?.defaultIsVirtual || vbCableDefaultWarn) &&
                  virtualAudio?.defaultOutputDevice ? (
                    <div className="inline-warning" style={{ marginTop: 10 }}>
                      <strong>{t.virtualMicDefaultWarn}:</strong>{" "}
                      {t.virtualMicDefaultSwitchWarn(virtualAudio.defaultOutputDevice)}
                    </div>
                  ) : null}

                  {vbCableNotice ? <small>{vbCableNotice}</small> : null}

                  <div className="button-row" style={{ marginTop: 12 }}>
                    <button
                      className={virtualAudio?.hasVirtualDevice ? "" : "primary"}
                      type="button"
                      onClick={() => void handleInstallVbCable()}
                      disabled={installingVbCable}
                    >
                      {isStoreBuild
                        ? t.openVbCablePage
                        : installingVbCable
                          ? t.installingVbCable
                          : t.installVbCable}
                    </button>
                    <button type="button" onClick={() => void handleOpenSoundSettings()}>
                      {t.openSoundSettings}
                    </button>
                  </div>

                  <small style={{ marginTop: 10 }}>
                    {t.virtualMicRebootHint}
                    <br />
                    {t.virtualMicCreditPrefix}
                    <a
                      href="https://vb-audio.com/Cable/"
                      className="inline-link"
                      onClick={(event) => {
                        event.preventDefault();
                        void openUrl("https://vb-audio.com/Cable/");
                      }}
                    >
                      {t.virtualMicCreditLink}
                    </a>
                  </small>
                </section>

                <section className="studio-card">
                  <h2>{t.behaviorTitle}</h2>
                  <div className="prefs-list">
                    <label className="switch-row">
                      <input
                        type="checkbox"
                        checked={autoStartReceiver}
                        onChange={(event) => setAutoStartReceiver(event.currentTarget.checked)}
                      />
                      <div>
                        <div className="pref-title">{t.autoStartReceiverLabel}</div>
                        <small className="pref-hint">{t.autoStartReceiverHint}</small>
                      </div>
                    </label>
                    <label className="switch-row">
                      <input
                        type="checkbox"
                        checked={closeToTray}
                        onChange={(event) => setCloseToTray(event.currentTarget.checked)}
                      />
                      <div>
                        <div className="pref-title">{t.closeToTrayLabel}</div>
                        <small className="pref-hint">{t.closeToTrayHint}</small>
                      </div>
                    </label>
                    {isStoreBuild ? (
                      <div className="section-header-row" style={{ marginBottom: 10 }}>
                        <div style={{ flex: 1, minWidth: 0 }}>
                          <div className="pref-title">{t.autostartWindowsLabel}</div>
                          <small className="pref-hint">{t.autostartStoreHint}</small>
                        </div>
                        <button
                          type="button"
                          className="compact-btn"
                          onClick={() => void handleOpenStartupSettings()}
                        >
                          {t.openStartupSettings}
                        </button>
                      </div>
                    ) : (
                      <label className="switch-row">
                        <input
                          type="checkbox"
                          checked={autostartEnabled}
                          onChange={(event) => void handleAutostartToggle(event.currentTarget.checked)}
                        />
                        <div>
                          <div className="pref-title">{t.autostartWindowsLabel}</div>
                          <small className="pref-hint">{t.autostartWindowsHint}</small>
                        </div>
                      </label>
                    )}
                    <label className="switch-row">
                      <input
                        type="checkbox"
                        checked={startMinimized}
                        onChange={(event) => setStartMinimized(event.currentTarget.checked)}
                      />
                      <div>
                        <div className="pref-title">{t.startMinimizedLabel}</div>
                        <small className="pref-hint">{t.startMinimizedHint}</small>
                      </div>
                    </label>
                  </div>
                </section>

                <section className="studio-card">
                  <h2>{t.tuningTitle}</h2>
                  <div className="settings-grid">
                    <div>
                      <label htmlFor="jitter-startup-packets">{t.jitterStartupLabel}</label>
                      <input
                        id="jitter-startup-packets"
                        value={jitterStartupPackets}
                        onChange={(event) => setJitterStartupPackets(event.currentTarget.value)}
                        placeholder="4"
                        inputMode="numeric"
                        disabled={status.running}
                      />
                      <small>{t.jitterStartupHint}</small>
                    </div>
                    <div>
                      <label htmlFor="jitter-max-pending">{t.jitterMaxPendingLabel}</label>
                      <input
                        id="jitter-max-pending"
                        value={jitterMaxPendingPackets}
                        onChange={(event) => setJitterMaxPendingPackets(event.currentTarget.value)}
                        placeholder="32"
                        inputMode="numeric"
                        disabled={status.running}
                      />
                      <small>{t.jitterMaxPendingHint}</small>
                    </div>
                    <div>
                      <label htmlFor="max-buffer-ms">{t.maxBufferMsLabel}</label>
                      <input
                        id="max-buffer-ms"
                        value={maxBufferMs}
                        onChange={(event) => setMaxBufferMs(event.currentTarget.value)}
                        placeholder="300"
                        inputMode="numeric"
                        disabled={status.running}
                      />
                      <small>{t.maxBufferMsHint}</small>
                    </div>
                  </div>
                </section>

                {!isStoreBuild ? (
                  <section className="studio-card">
                    <div className="section-header-row">
                      <div>
                        <h2 style={{ margin: 0 }}>{t.updatesTitle}</h2>
                        <small>
                          {t.currentVersionLabel}: <b>v{appVersion || "0.0.0"}</b>
                        </small>
                      </div>
                      <button
                        type="button"
                        className="compact-btn"
                        onClick={() => void checkForUpdates(false)}
                        disabled={checkingUpdate || installingUpdate}
                      >
                        {checkingUpdate ? t.checkingUpdates : t.checkUpdates}
                      </button>
                    </div>
                    {updateMessage && !availableUpdate ? <small>{updateMessage}</small> : null}
                  </section>
                ) : null}

                <section className="studio-card">
                  <h2>{t.manualSectionTitle}</h2>
                  <small>{t.manualSectionHint}</small>
                  <details className="fw-details">
                    <summary>{t.manualOpenSummary}</summary>
                    <div style={{ marginTop: 12 }}>
                      <div className="chip-row" style={{ marginBottom: 12 }}>
                        {networkInterfaces.length > 0 ? (
                          networkInterfaces.map((iface) => (
                            <span key={`manual-${iface.name}-${iface.ip}`} className="chip">
                              {iface.name} [{iface.ip}]
                            </span>
                          ))
                        ) : (
                          <small>{t.qrNoLanIp}</small>
                        )}
                      </div>

                      <label htmlFor="udp-port">{t.udpPortLabel}</label>
                      <input
                        id="udp-port"
                        value={port}
                        onChange={(event) => setPort(event.currentTarget.value)}
                        placeholder="49000"
                        inputMode="numeric"
                        disabled={status.running}
                      />
                      <small style={{ marginBottom: 10 }}>
                        {t.discoveryPortHint}{" "}
                        <b>{Number.isFinite(discoveryPort) ? discoveryPort : "-"}</b>.
                      </small>

                      <label className="switch-row">
                        <input
                          type="checkbox"
                          checked={secureMode}
                          onChange={(event) => setSecureMode(event.currentTarget.checked)}
                          disabled={status.running}
                        />
                        <span>{t.secureModeLabel}</span>
                      </label>
                      <label htmlFor="pair-code">{t.pairCodeLabel}</label>
                      <div className="pair-row">
                        <input
                          id="pair-code"
                          value={pairCode}
                          onChange={(event) => setPairCode(event.currentTarget.value)}
                          disabled={status.running}
                        />
                        <button type="button" onClick={() => void handleCopyPairCode()}>
                          {copiedCode ? t.copied : t.copyPairCode}
                        </button>
                      </div>
                      <button
                        type="button"
                        style={{ marginTop: 8 }}
                        onClick={() => setPairCode(generatePairCode())}
                        disabled={status.running}
                      >
                        {t.regenerate}
                      </button>
                      <small>{t.pairCodeHint}</small>
                    </div>
                  </details>
                </section>
              </>
            ) : null}
          </div>
        </main>
      </div>
    </div>
  );
}

export default App;
