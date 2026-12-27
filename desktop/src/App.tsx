import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { getVersion } from "@tauri-apps/api/app";
import { invoke } from "@tauri-apps/api/core";
import { openUrl } from "@tauri-apps/plugin-opener";
import { relaunch } from "@tauri-apps/plugin-process";
import { check, type Update } from "@tauri-apps/plugin-updater";
import QRCode from "qrcode";
import { getTranslations, type LanguagePref, type ThemePref } from "./i18n";
import "./App.css";

type TabId = "home" | "settings" | "diagnostics";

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
  const [qrIp, setQrIp] = useState("");
  const [showQr, setShowQr] = useState(false);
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

  const lanIps = useMemo(() => {
    const seen = new Set<string>();
    const list: string[] = [];
    for (const iface of networkInterfaces) {
      if (!seen.has(iface.ip)) {
        seen.add(iface.ip);
        list.push(iface.ip);
      }
    }
    return list;
  }, [networkInterfaces]);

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

  // Pick a sensible LAN IP for QR generation (locked to chosen interface when pinned)
  useEffect(() => {
    if (selectedInterfaceInfo) {
      if (qrIp !== selectedInterfaceInfo.ip) {
        setQrIp(selectedInterfaceInfo.ip);
      }
      return;
    }
    if (lanIps.length === 0) {
      setQrIp("");
      return;
    }
    if (!qrIp || !lanIps.includes(qrIp)) {
      const preferred =
        lanIps.find((ip) => ip.startsWith("192.168.")) ??
        lanIps.find((ip) => ip.startsWith("10.")) ??
        lanIps[0];
      setQrIp(preferred);
    }
  }, [lanIps, qrIp, selectedInterfaceInfo]);

  // Render QR code data URL whenever QR modal is open or payload changes
  useEffect(() => {
    if (!showQr || !qrIp || !Number.isInteger(parsedPort) || parsedPort < 1 || parsedPort > 65534) {
      setQrDataUrl(null);
      return;
    }
    let cancelled = false;
    const params = new URLSearchParams({
      ip: qrIp,
      port: String(parsedPort),
      code: pairCode.trim(),
      secure: secureMode ? "1" : "0",
    });
    if (hostInfo.hostId) {
      params.set("id", hostInfo.hostId);
    }
    if (hostInfo.hostName) {
      params.set("name", hostInfo.hostName);
    }
    const uri = `micowireless://pair?${params.toString()}`;
    void QRCode.toDataURL(uri, {
      width: 240,
      margin: 2,
      color: { dark: "#0f172a", light: "#ffffff" },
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
  }, [showQr, qrIp, parsedPort, pairCode, secureMode, hostInfo]);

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
    const intervalMs = status.running ? 100 : 500;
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
    setCheckingFirewall(true);
    try {
      const result = await invoke<FirewallStatus>("check_firewall_status", {
        port: targetPort,
      });
      setFirewallStatus(result);
    } catch (err) {
      setError(String(err));
    } finally {
      setCheckingFirewall(false);
    }
  };

  const handleConfigureFirewall = async () => {
    if (!Number.isInteger(parsedPort) || parsedPort < 1 || parsedPort > 65534) {
      setError(t.errInvalidPort);
      return;
    }
    setError(null);
    setConfiguringFirewall(true);
    try {
      const result = await invoke<FirewallStatus>("configure_windows_firewall", {
        port: parsedPort,
      });
      setFirewallStatus(result);
      setNotice(t.fwUpdatedNotice(parsedPort, discoveryPort));
    } catch (err) {
      setError(String(err));
    } finally {
      setConfiguringFirewall(false);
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

  const handleCopyPairCode = async () => {
    try {
      await navigator.clipboard.writeText(pairCode.trim());
      setCopiedCode(true);
      window.setTimeout(() => setCopiedCode(false), 1600);
    } catch {
      // Ignore clipboard failure
    }
  };

  const handleStart = async () => {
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

  const handleStop = async () => {
    setError(null);
    try {
      await invoke("stop_receiver");
      setNotice(t.noticeReceiverStopped);
    } catch (err) {
      setError(String(err));
    }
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

  const meterPercent = status.muted ? 0 : Math.min(100, Math.round(status.audioLevel * 100));
  const settingsHasAlert =
    virtualAudio !== null && (!virtualAudio.hasVirtualDevice || virtualAudio.defaultIsVirtual || vbCableDefaultWarn);
  const diagnosticsHasAlert =
    firewallStatus !== null && (firewallStatus.status === "blocked" || firewallStatus.status === "warning");

  const heroStatusClass = !status.running
    ? ""
    : status.muted
      ? "chip-warn"
      : status.connectedPhone?.connected
        ? "chip-live"
        : "chip-warn";
  const heroStatusText = !status.running
    ? t.idle
    : status.muted
      ? t.mutedChip
      : status.connectedPhone?.connected
        ? t.phoneConnected
        : t.waiting;

  return (
    <main className="app-shell">
      <div className="background">
        <div className="blob blob-a" />
        <div className="blob blob-b" />
      </div>

      <section className="glass-card header-card">
        <div className="header-row">
          <div>
            <div className="title-row">
              <h1>micOwireless</h1>
              {appVersion ? <span className="chip">v{appVersion}</span> : null}
              {isStoreBuild ? <span className="chip chip-live">{t.storeBadge}</span> : null}
              {isPortable ? <span className="chip chip-warn">{t.portableBadge}</span> : null}
            </div>
            <p>{t.subtitle}</p>
          </div>
          <div className="header-actions">
            <div className="chip-row">
              <div className="lang-switcher" role="group" aria-label="Theme">
                <button
                  type="button"
                  className={`lang-pill ${theme === "auto" ? "active" : ""}`}
                  onClick={() => setTheme("auto")}
                >
                  {t.themeAuto}
                </button>
                <button
                  type="button"
                  className={`lang-pill ${theme === "light" ? "active" : ""}`}
                  onClick={() => setTheme("light")}
                >
                  {t.themeLight}
                </button>
                <button
                  type="button"
                  className={`lang-pill ${theme === "dark" ? "active" : ""}`}
                  onClick={() => setTheme("dark")}
                >
                  {t.themeDark}
                </button>
              </div>
              <div className="lang-switcher" role="group" aria-label="Language">
                <button
                  type="button"
                  className={`lang-pill ${language === "auto" ? "active" : ""}`}
                  onClick={() => setLanguage("auto")}
                >
                  {t.langAuto}
                </button>
                <button
                  type="button"
                  className={`lang-pill ${language === "pt-BR" ? "active" : ""}`}
                  onClick={() => setLanguage("pt-BR")}
                >
                  {t.langPt}
                </button>
                <button
                  type="button"
                  className={`lang-pill ${language === "en" ? "active" : ""}`}
                  onClick={() => setLanguage("en")}
                >
                  {t.langEn}
                </button>
              </div>
            </div>
            {!isStoreBuild ? (
              <button
                type="button"
                className="compact-btn"
                onClick={() => void checkForUpdates(false)}
                disabled={checkingUpdate || installingUpdate}
              >
                {checkingUpdate ? t.checkingUpdates : t.checkUpdates}
              </button>
            ) : null}
          </div>
        </div>
        {updateMessage && !availableUpdate ? <small>{updateMessage}</small> : null}

        <nav className="tab-bar" role="tablist">
          <button
            type="button"
            role="tab"
            aria-selected={activeTab === "home"}
            className={`tab-btn ${activeTab === "home" ? "active" : ""}`}
            onClick={() => setActiveTab("home")}
          >
            {t.tabHome}
          </button>
          <button
            type="button"
            role="tab"
            aria-selected={activeTab === "settings"}
            className={`tab-btn ${activeTab === "settings" ? "active" : ""}`}
            onClick={() => setActiveTab("settings")}
          >
            {t.tabSettings}
            {settingsHasAlert ? <span className="tab-dot" /> : null}
          </button>
          <button
            type="button"
            role="tab"
            aria-selected={activeTab === "diagnostics"}
            className={`tab-btn ${activeTab === "diagnostics" ? "active" : ""}`}
            onClick={() => setActiveTab("diagnostics")}
          >
            {t.tabDiagnostics}
            {diagnosticsHasAlert ? <span className="tab-dot" /> : null}
          </button>
        </nav>
      </section>

      {!isStoreBuild && availableUpdate ? (
        <section className="glass-card update-card">
          <h2>{t.updateAvailableTitle(availableUpdate.version)}</h2>
          <p>
            {availableUpdate.body
              ? availableUpdate.body.slice(0, 240)
              : t.updateAvailableBodyFallback(availableUpdate.version)}
          </p>
          {updateProgress !== null ? (
            <div className="progress-bar" aria-label="Download progress">
              <div className="progress-fill" style={{ width: `${updateProgress}%` }} />
            </div>
          ) : null}
          {updateMessage ? <small>{updateMessage}</small> : null}
          <div className="button-row" style={{ marginTop: 12 }}>
            <button
              className="primary"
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
        </section>
      ) : null}

      {activeTab === "home" ? (
        <>
          {settingsHasAlert ? (
            <section className="glass-card alert-banner">
              <div className="alert-banner-row">
                <div>
                  <strong>
                    {virtualAudio?.defaultIsVirtual || vbCableDefaultWarn
                      ? t.virtualMicDefaultWarn
                      : t.virtualMicTitle}
                  </strong>
                  <p>
                    {virtualAudio?.defaultIsVirtual || vbCableDefaultWarn
                      ? t.virtualMicDefaultSwitchWarn(virtualAudio?.defaultOutputDevice ?? "")
                      : t.virtualMicBodyMissing}
                  </p>
                </div>
                <div className="alert-banner-actions">
                  {virtualAudio?.defaultIsVirtual || vbCableDefaultWarn ? (
                    <button type="button" className="compact-btn primary" onClick={() => void handleOpenSoundSettings()}>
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
                  <button type="button" className="compact-btn" onClick={() => setActiveTab("settings")}>
                    {t.alertOpenSettings}
                  </button>
                </div>
              </div>
            </section>
          ) : null}

          {diagnosticsHasAlert ? (
            <section className="glass-card alert-banner">
              <div className="alert-banner-row">
                <div>
                  <strong>
                    {t.firewallTitle}:{" "}
                    {firewallStatus?.status === "blocked" ? t.fwBlocked : t.fwNeedsRule}
                  </strong>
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
                </div>
                <div className="alert-banner-actions">
                  <button
                    type="button"
                    className="compact-btn primary"
                    onClick={() => void handleConfigureFirewall()}
                    disabled={configuringFirewall}
                  >
                    {configuringFirewall ? t.fwWaitingUac : t.fwAllowAdmin}
                  </button>
                  <button type="button" className="compact-btn" onClick={() => setActiveTab("diagnostics")}>
                    {t.alertOpenDiagnostics}
                  </button>
                </div>
              </div>
            </section>
          ) : null}

          <section className="glass-card">
            <div className="section-header-row">
              <h2>{t.connectionTitle}</h2>
              <div className="chip-row">
                <span className={`chip ${heroStatusClass}`}>{heroStatusText}</span>
                {status.running && status.latencyMs !== null ? (
                  <span className="chip">
                    {t.latencyChip}: {status.latencyMs} ms
                  </span>
                ) : null}
                {status.running && status.activeBindIp ? (
                  <span className="chip">
                    {t.boundInterfaceChip}:{" "}
                    {status.activeBindInterface
                      ? `${status.activeBindInterface} [${status.activeBindIp}]`
                      : status.activeBindIp}
                  </span>
                ) : null}
              </div>
            </div>

            {status.connectedPhone ? (
              <div className="chip-row" style={{ marginTop: 10 }}>
                <span className="chip">
                  {status.connectedPhone.deviceName || t.phoneGenericName}
                </span>
                <span className="chip">
                  {status.connectedPhone.ip}:{status.connectedPhone.sourcePort}
                </span>
                <span className="chip">
                  {status.connectedPhone.sampleRate / 1000} kHz •{" "}
                  {status.connectedPhone.channels === 1 ? t.mono : t.stereo}
                </span>
                <span className="chip">
                  {status.connectedPhone.codec === "opus" ? t.codecOpus : t.codecPcm16}
                </span>
                <span className="chip">
                  {status.connectedPhone.encrypted ? t.encrypted : t.unencrypted}
                </span>
              </div>
            ) : status.running ? (
              <small>
                {t.waitingPhone(Number.isFinite(parsedPort) ? String(parsedPort) : "-")}
                {status.packetsReceived === 0 && diagnosticsHasAlert ? t.waitingPhoneFirewallHint : ""}
              </small>
            ) : (
              <small>{t.startToAcceptPhone}</small>
            )}

            <label htmlFor="device-select" style={{ marginTop: 14 }}>
              {t.outputDeviceLabel}
            </label>
            <div className="pair-row">
              <select
                id="device-select"
                value={selectedDevice}
                onChange={(event) => setSelectedDevice(event.currentTarget.value)}
                disabled={status.running}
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
              <button
                type="button"
                onClick={() => void refreshDevices(true)}
                disabled={refreshingDevices || status.running}
              >
                {t.refreshDevices}
              </button>
            </div>

            {outputDevices.length > 0 && !selectedIsVirtual ? (
              <div className="inline-warning">
                <strong>{t.speakerWarnTitle}:</strong> {t.speakerWarnBody}
              </div>
            ) : null}

            <label htmlFor="interface-select" style={{ marginTop: 14 }}>
              {t.networkInterfaceLabel}
            </label>
            <div className="pair-row">
              <select
                id="interface-select"
                value={selectedInterface}
                onChange={(event) => setSelectedInterface(event.currentTarget.value)}
                disabled={status.running}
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
              <button
                type="button"
                onClick={() => void refreshInterfaces(true)}
                disabled={refreshingInterfaces || status.running}
              >
                {t.refreshInterfaces}
              </button>
            </div>
            <small>{t.networkInterfaceHint}</small>

            <div className="button-row-3" style={{ marginTop: 12 }}>
              <button
                className="primary"
                type="button"
                onClick={() => void handleStart()}
                disabled={status.running}
              >
                {t.startReceiver}
              </button>
              <button type="button" onClick={() => void handleStop()} disabled={!status.running}>
                {t.stopReceiver}
              </button>
              <button
                type="button"
                className={status.muted ? "muted-btn" : ""}
                onClick={() => void handleToggleMute()}
              >
                {status.muted ? t.unmute : t.mute}
              </button>
            </div>

            <div className="meter-block">
              <div className="meter-label-row">
                <span>{t.micLevelLabel}</span>
                <span>{status.muted ? t.mutedChip : `${meterPercent}%`}</span>
              </div>
              <div className={`vu-track ${status.muted ? "is-muted" : ""}`} aria-label={t.micLevelLabel}>
                <div className="vu-fill" style={{ width: `${meterPercent}%` }} />
              </div>
            </div>

            <div className="gain-block">
              <div className="meter-label-row">
                <label htmlFor="gain-slider" style={{ margin: 0 }}>
                  {t.gainLabel}: <b>{gainPercent}%</b>
                </label>
                <button
                  type="button"
                  className="link-btn"
                  onClick={() => handleGainChange(100)}
                  disabled={gainPercent === 100}
                >
                  {t.resetGain}
                </button>
              </div>
              <input
                id="gain-slider"
                type="range"
                min={0}
                max={200}
                step={5}
                value={gainPercent}
                onChange={(event) => handleGainChange(Number(event.currentTarget.value))}
              />
            </div>

            {status.lastError ? <p className="error">{status.lastError}</p> : null}
            {error ? <p className="error">{error}</p> : null}
          </section>

          <section className="glass-card">
            <div className="section-header-row">
              <div>
                <h2>{t.pairQrTitle}</h2>
                <small style={{ marginTop: 4 }}>{t.pairQrSubtitle}</small>
              </div>
              <button
                type="button"
                className="compact-btn primary"
                onClick={() => setShowQr((prev) => !prev)}
              >
                {showQr ? t.hideQr : t.showQr}
              </button>
            </div>

            <div className="pair-summary-row">
              {hostInfo.hostName ? (
                <span className="chip">
                  {t.pcNameChip}: {hostInfo.hostName}
                </span>
              ) : null}
              <span className="chip">
                {secureMode ? t.encrypted : t.unencrypted}
              </span>
            </div>

            {showQr ? (
              <div className="qr-panel">
                {!selectedInterfaceInfo && lanIps.length > 1 ? (
                  <div style={{ width: "100%", maxWidth: 260 }}>
                    <label htmlFor="qr-ip-select">{t.qrIpLabel}</label>
                    <select
                      id="qr-ip-select"
                      value={qrIp}
                      onChange={(event) => setQrIp(event.currentTarget.value)}
                    >
                      {lanIps.map((ip) => (
                        <option key={ip} value={ip}>
                          {ip}
                        </option>
                      ))}
                    </select>
                  </div>
                ) : null}
                {qrDataUrl ? (
                  <img className="qr-image" src={qrDataUrl} alt="micOwireless pairing QR code" />
                ) : (
                  <small>{t.qrNoLanIp}</small>
                )}
              </div>
            ) : null}
          </section>
        </>
      ) : null}

      {activeTab === "settings" ? (
        <>
          <section className={`glass-card ${settingsHasAlert ? "highlight-warn-card" : ""}`}>
            <div className="section-header-row">
              <h2>{t.virtualMicTitle}</h2>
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
              <div className="inline-warning">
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

            <small>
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

          <section className="glass-card">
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

          <section className="glass-card">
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
                  {t.discoveryPortHint} <b>{Number.isFinite(discoveryPort) ? discoveryPort : "-"}</b>.
                </small>

                <label className="switch-row">
                  <input
                    type="checkbox"
                    checked={secureMode}
                    onChange={(event) => setSecureMode(event.currentTarget.checked)}
                    disabled={status.running}
                  />
                  {t.secureModeLabel}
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
                  onClick={() => setPairCode(generatePairCode())}
                  disabled={status.running}
                >
                  {t.regenerate}
                </button>
                <small>{t.pairCodeHint}</small>
              </div>
            </details>
          </section>

          <section className="glass-card">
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
        </>
      ) : null}

      {activeTab === "diagnostics" ? (
        <>
          <section className="glass-card">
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
            {firewallStatus?.fixCommand ? (
              <details className="fw-details">
                <summary>{t.fwManualSummary}</summary>
                <code className="code-box">{firewallStatus.fixCommand}</code>
              </details>
            ) : null}
          </section>

          <section className="glass-card">
            <div className="section-header-row">
              <h2>{t.desktopIpsTitle}</h2>
              <button
                type="button"
                className="compact-btn"
                onClick={() => void refreshInterfaces(true)}
                disabled={refreshingInterfaces}
              >
                {t.refreshInterfaces}
              </button>
            </div>
            <div className="chip-row" style={{ marginTop: 8 }}>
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

          <section className="glass-card">
            <h2>{t.statusTitle}</h2>
            <div className="chip-row">
              <span className={`chip ${heroStatusClass}`}>{heroStatusText}</span>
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
              <span className="chip">
                {t.outputChip}: {selectedDeviceLabel}
              </span>
              {status.outputSampleRate > 0 ? (
                <span className="chip">
                  {t.outputFormatChip}: {status.outputSampleRate / 1000} kHz •{" "}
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
            <p>{notice ?? t.noticeInitial}</p>
            {status.lastError ? <p className="error">{status.lastError}</p> : null}
            {error ? <p className="error">{error}</p> : null}
          </section>
        </>
      ) : null}
    </main>
  );
}

export default App;
