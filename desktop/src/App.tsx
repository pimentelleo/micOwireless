import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { getVersion } from "@tauri-apps/api/app";
import { invoke } from "@tauri-apps/api/core";
import { openUrl } from "@tauri-apps/plugin-opener";
import { relaunch } from "@tauri-apps/plugin-process";
import { check, type Update } from "@tauri-apps/plugin-updater";
import { getTranslations, type LanguagePref } from "./i18n";
import "./App.css";

type ConnectedPhone = {
  connected: boolean;
  ip: string;
  sourcePort: number;
  deviceName: string | null;
  sessionId: string;
  sampleRate: number;
  channels: number;
  encrypted: boolean;
  lastSeenMs: number;
};

type ReceiverStatus = {
  running: boolean;
  muted: boolean;
  gainPercent: number;
  audioLevel: number;
  outputSampleRate: number;
  outputChannels: number;
  packetsReceived: number;
  packetsDropped: number;
  droppedSamples: number;
  decryptFailures: number;
  parseErrors: number;
  discoveryRequests: number;
  connectedPhone: ConnectedPhone | null;
  lastError: string | null;
};

type FirewallStatus = {
  status: "ok" | "warning" | "blocked" | "unknown";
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
};

const receiverSampleRate = 48_000;

const defaultStatus: ReceiverStatus = {
  running: false,
  muted: false,
  gainPercent: 100,
  audioLevel: 0,
  outputSampleRate: 0,
  outputChannels: 0,
  packetsReceived: 0,
  packetsDropped: 0,
  droppedSamples: 0,
  decryptFailures: 0,
  parseErrors: 0,
  discoveryRequests: 0,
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
  const [language, setLanguage] = useState<LanguagePref>("auto");
  const [port, setPort] = useState("49000");
  const [outputDevices, setOutputDevices] = useState<string[]>([]);
  const [selectedDevice, setSelectedDevice] = useState("");
  const [localIps, setLocalIps] = useState<string[]>([]);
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
    [t],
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

  const refreshDevices = useCallback(async (showNotice = false) => {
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
  }, [t.noticeDevicesRefreshed]);

  const startReceiverWithConfig = useCallback(
    async (cfg: {
      port: number;
      deviceName: string;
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
      try {
        const [loaded, devices, ips, vAudio, autostart, version, portable, currentStatus] =
          await Promise.all([
            invoke<DesktopSettings>("load_settings"),
            invoke<string[]>("list_output_devices"),
            invoke<string[]>("list_local_ipv4"),
            invoke<VirtualAudioStatus>("check_virtual_audio"),
            invoke<boolean>("get_autostart").catch(() => false),
            getVersion().catch(() => ""),
            invoke<boolean>("is_portable_mode").catch(() => false),
            invoke<ReceiverStatus>("receiver_status").catch(() => defaultStatus),
          ]);

        setLanguage(loaded.language ?? "auto");
        setPort(String(loaded.port));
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
        setLocalIps(ips);
        setVirtualAudio(vAudio);
        setAppVersion(version);
        setIsPortable(portable);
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

      if (!updateCheckedOnBoot.current) {
        updateCheckedOnBoot.current = true;
        void checkForUpdates(true);
      }
    };

    void bootstrap();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  // Poll faster (100ms) while running for a smooth VU meter, slower (500ms) while idle.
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

  // Persist settings automatically (debounced) whenever user edits them.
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

  const handleStart = async () => {
    await startReceiverWithConfig({
      port: parsedPort,
      deviceName: selectedDevice,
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
      // Ignored during rapid dragging; final value is saved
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
  const showVirtualMicAlert =
    virtualAudio !== null && (!virtualAudio.hasVirtualDevice || virtualAudio.defaultIsVirtual || vbCableDefaultWarn);

  return (
    <main className="app-shell">
      <div className="background">
        <div className="blob blob-a" />
        <div className="blob blob-b" />
      </div>

      <section className="glass-card header-card">
        <div className="header-row">
          <div>
            <h1>micOwireless Desktop</h1>
            <p>{t.subtitle}</p>
          </div>
          <div className="header-actions">
            <div className="chip-row">
              {appVersion ? <span className="chip">v{appVersion}</span> : null}
              {isPortable ? <span className="chip chip-warn">{t.portableBadge}</span> : null}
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
            <button
              type="button"
              className="compact-btn"
              onClick={() => void checkForUpdates(false)}
              disabled={checkingUpdate || installingUpdate}
            >
              {checkingUpdate ? t.checkingUpdates : t.checkUpdates}
            </button>
          </div>
        </div>
        {updateMessage && !availableUpdate ? <small>{updateMessage}</small> : null}
      </section>

      {availableUpdate ? (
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

      <section className={`glass-card ${showVirtualMicAlert ? "highlight-warn-card" : ""}`}>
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
            {installingVbCable ? t.installingVbCable : t.installVbCable}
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
        <h2>{t.connectionTitle}</h2>
        <label htmlFor="udp-port">{t.udpPortLabel}</label>
        <input
          id="udp-port"
          value={port}
          onChange={(event) => setPort(event.currentTarget.value)}
          placeholder="49000"
          inputMode="numeric"
          disabled={status.running}
        />
        <small>
          {t.discoveryPortHint} <b>{Number.isFinite(discoveryPort) ? discoveryPort : "-"}</b>.
        </small>

        <label htmlFor="device-select" style={{ marginTop: 10 }}>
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

      <section className="glass-card">
        <h2>{t.securityTitle}</h2>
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
          <button
            type="button"
            onClick={() => setPairCode(generatePairCode())}
            disabled={status.running}
          >
            {t.regenerate}
          </button>
        </div>
        <small>{t.pairCodeHint}</small>
      </section>

      <section className="glass-card">
        <h2>{t.desktopIpsTitle}</h2>
        <div className="chip-row">
          {localIps.map((ip) => (
            <span key={ip} className="chip">
              {ip}
            </span>
          ))}
        </div>
      </section>

      <section className="glass-card">
        <h2>{t.connectedPhoneTitle}</h2>
        {status.connectedPhone ? (
          <div className="chip-row">
            <span
              className={`chip ${status.connectedPhone.connected ? "chip-live" : "chip-warn"}`}
            >
              {status.connectedPhone.connected
                ? t.phoneConnected
                : t.phoneSignalLost(Math.round(status.connectedPhone.lastSeenMs / 1000))}
            </span>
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
              {status.connectedPhone.encrypted ? t.encrypted : t.unencrypted}
            </span>
            <span className="chip">
              {t.sessionLabel}: {status.connectedPhone.sessionId}
            </span>
          </div>
        ) : status.running ? (
          <p>
            {t.waitingPhone(Number.isFinite(parsedPort) ? String(parsedPort) : "-")}
            {status.packetsReceived === 0 &&
            firewallStatus &&
            (firewallStatus.status === "warning" || firewallStatus.status === "blocked")
              ? t.waitingPhoneFirewallHint
              : ""}
          </p>
        ) : (
          <p>{t.startToAcceptPhone}</p>
        )}
      </section>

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
        <p>{firewallStatus?.summary ?? t.fwCheckingSummary}</p>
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
        <h2>{t.statusTitle}</h2>
        <div className="chip-row">
          <span className={`chip ${status.running ? (status.muted ? "chip-warn" : "chip-live") : ""}`}>
            {status.running ? (status.muted ? t.mutedChip : t.live) : t.idle}
          </span>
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
        </div>
        <p>{notice ?? t.noticeInitial}</p>
        {status.lastError ? <p className="error">{status.lastError}</p> : null}
        {error ? <p className="error">{error}</p> : null}
      </section>
    </main>
  );
}

export default App;
