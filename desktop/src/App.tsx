import { useEffect, useMemo, useRef, useState } from "react";
import { getVersion } from "@tauri-apps/api/app";
import { invoke } from "@tauri-apps/api/core";
import { openUrl } from "@tauri-apps/plugin-opener";
import { relaunch } from "@tauri-apps/plugin-process";
import { check, type Update } from "@tauri-apps/plugin-updater";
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

const receiverSampleRate = 48_000;

const defaultStatus: ReceiverStatus = {
  running: false,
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

function App() {
  const [port, setPort] = useState("49000");
  const [outputDevices, setOutputDevices] = useState<string[]>([]);
  const [selectedDevice, setSelectedDevice] = useState("");
  const [localIps, setLocalIps] = useState<string[]>([]);
  const [secureMode, setSecureMode] = useState(true);
  const [pairCode, setPairCode] = useState(() => generatePairCode());
  const [jitterStartupPackets, setJitterStartupPackets] = useState("4");
  const [jitterMaxPendingPackets, setJitterMaxPendingPackets] = useState("32");
  const [maxBufferMs, setMaxBufferMs] = useState("5000");
  const [status, setStatus] = useState<ReceiverStatus>(defaultStatus);
  const [firewallStatus, setFirewallStatus] = useState<FirewallStatus | null>(null);
  const [checkingFirewall, setCheckingFirewall] = useState(false);
  const [configuringFirewall, setConfiguringFirewall] = useState(false);
  const [appVersion, setAppVersion] = useState("");
  const [isPortable, setIsPortable] = useState(false);
  const [availableUpdate, setAvailableUpdate] = useState<Update | null>(null);
  const [checkingUpdate, setCheckingUpdate] = useState(false);
  const [installingUpdate, setInstallingUpdate] = useState(false);
  const [updateMessage, setUpdateMessage] = useState<string | null>(null);
  const [updateProgress, setUpdateProgress] = useState<number | null>(null);
  const updateCheckedOnBoot = useRef(false);
  const [notice, setNotice] = useState(
    "Start receiver, then use Discover in the mobile app.",
  );
  const [error, setError] = useState<string | null>(null);

  const checkForUpdates = async (silent: boolean) => {
    setCheckingUpdate(true);
    if (!silent) {
      setUpdateMessage(null);
    }
    try {
      const update = await check();
      if (update) {
        setAvailableUpdate(update);
        setUpdateMessage(`Version v${update.version} is available.`);
      } else {
        setAvailableUpdate(null);
        if (!silent) {
          setUpdateMessage("You are already on the latest version.");
        }
      }
    } catch (err) {
      if (!silent) {
        setUpdateMessage(`Could not check for updates: ${String(err)}`);
      }
    } finally {
      setCheckingUpdate(false);
    }
  };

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
    setUpdateMessage(`Downloading v${availableUpdate.version}…`);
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
          setUpdateMessage("Installing update and restarting…");
        }
      });
      await relaunch();
    } catch (err) {
      setUpdateMessage(`Update failed: ${String(err)}`);
      setInstallingUpdate(false);
      setUpdateProgress(null);
    }
  };

  useEffect(() => {
    const bootstrap = async () => {
      try {
        const [devices, ips, version, portable] = await Promise.all([
          invoke<string[]>("list_output_devices"),
          invoke<string[]>("list_local_ipv4"),
          getVersion().catch(() => ""),
          invoke<boolean>("is_portable_mode").catch(() => false),
        ]);
        setOutputDevices(devices);
        setLocalIps(ips);
        setAppVersion(version);
        setIsPortable(portable);
        setSelectedDevice((current) => {
          if (current || devices.length === 0) {
            return current;
          }
          return devices[0];
        });
      } catch (err) {
        setError(String(err));
      }
      if (!updateCheckedOnBoot.current) {
        updateCheckedOnBoot.current = true;
        void checkForUpdates(true);
      }
    };

    const updateStatus = async () => {
      try {
        const current = await invoke<ReceiverStatus>("receiver_status");
        setStatus(current);
      } catch (err) {
        setError(String(err));
      }
    };

    bootstrap();
    updateStatus();
    const timer = window.setInterval(updateStatus, 500);
    return () => window.clearInterval(timer);
  }, []);

  const selectedDeviceLabel = useMemo(() => {
    if (!selectedDevice) {
      return "Default system output";
    }
    return selectedDevice;
  }, [selectedDevice]);

  const parsedPort = useMemo(() => Number(port), [port]);
  const discoveryPort = useMemo(() => parsedPort + 1, [parsedPort]);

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
      setError("UDP port must be between 1 and 65534.");
      return;
    }
    setError(null);
    setConfiguringFirewall(true);
    try {
      const result = await invoke<FirewallStatus>("configure_windows_firewall", {
        port: parsedPort,
      });
      setFirewallStatus(result);
      setNotice(
        `Windows Firewall rules updated for UDP ${parsedPort} and ${discoveryPort}.`,
      );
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

  const handleStart = async () => {
    if (!Number.isInteger(parsedPort) || parsedPort < 1 || parsedPort > 65534) {
      setError("UDP port must be between 1 and 65534.");
      return;
    }
    if (secureMode && pairCode.trim().length < 6) {
      setError("Pair code must contain at least 6 characters.");
      return;
    }
    if (
      !Number.isInteger(parsedJitterStartupPackets) ||
      parsedJitterStartupPackets < 1 ||
      parsedJitterStartupPackets > 24
    ) {
      setError("Jitter startup packets must be between 1 and 24.");
      return;
    }
    if (
      !Number.isInteger(parsedJitterMaxPendingPackets) ||
      parsedJitterMaxPendingPackets < 4 ||
      parsedJitterMaxPendingPackets > 256
    ) {
      setError("Jitter max pending packets must be between 4 and 256.");
      return;
    }
    if (parsedJitterStartupPackets > parsedJitterMaxPendingPackets) {
      setError("Jitter startup packets cannot exceed max pending packets.");
      return;
    }
    if (
      !Number.isFinite(parsedMaxBufferMs) ||
      parsedMaxBufferMs < 100 ||
      parsedMaxBufferMs > 10000
    ) {
      setError("Max output buffer must be between 100 and 10000 ms.");
      return;
    }

    setError(null);
    try {
      await invoke("start_receiver", {
        port: parsedPort,
        deviceName: selectedDevice || null,
        secureMode,
        pairCode: secureMode ? pairCode.trim() : null,
        receiverTuning: {
          jitterStartupPackets: parsedJitterStartupPackets,
          jitterMaxPendingPackets: parsedJitterMaxPendingPackets,
          maxBufferSamples: parsedMaxBufferSamples,
        },
      });
      setNotice(
        `Receiver online on UDP ${parsedPort} (jitter ${parsedJitterStartupPackets}/${parsedJitterMaxPendingPackets}, buffer ${parsedMaxBufferMs} ms). Discovery listens on UDP ${discoveryPort}.`,
      );
    } catch (err) {
      setError(String(err));
    }
  };

  const handleStop = async () => {
    setError(null);
    try {
      await invoke("stop_receiver");
      setNotice("Receiver stopped.");
    } catch (err) {
      setError(String(err));
    }
  };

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
            <p>
              Encrypted wireless audio receiver with discovery + jitter-tolerant
              playback.
            </p>
          </div>
          <div className="header-actions">
            <div className="chip-row">
              {appVersion ? <span className="chip">v{appVersion}</span> : null}
              {isPortable ? <span className="chip chip-warn">Portable</span> : null}
            </div>
            <button
              type="button"
              className="compact-btn"
              onClick={() => void checkForUpdates(false)}
              disabled={checkingUpdate || installingUpdate}
            >
              {checkingUpdate ? "Checking…" : "Check for Updates"}
            </button>
          </div>
        </div>
        {updateMessage && !availableUpdate ? (
          <small>{updateMessage}</small>
        ) : null}
      </section>

      {availableUpdate ? (
        <section className="glass-card update-card">
          <h2>Update Available — v{availableUpdate.version}</h2>
          <p>
            {availableUpdate.body
              ? availableUpdate.body.slice(0, 240)
              : `A newer version (v${availableUpdate.version}) is ready to install.`}
          </p>
          {updateProgress !== null ? (
            <div className="progress-bar" aria-label="Download progress">
              <div
                className="progress-fill"
                style={{ width: `${updateProgress}%` }}
              />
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
                  ? `Updating… ${updateProgress}%`
                  : "Updating…"
                : isPortable
                  ? "Open Release Page"
                  : "Download & Install Update"}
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
              Later
            </button>
          </div>
        </section>
      ) : null}

      <section className="glass-card">
        <h2>Connection</h2>
        <label htmlFor="udp-port">UDP Port</label>
        <input
          id="udp-port"
          value={port}
          onChange={(event) => setPort(event.currentTarget.value)}
          placeholder="49000"
          inputMode="numeric"
        />
        <small>
          Mobile discovery scans UDP <b>{Number.isFinite(discoveryPort) ? discoveryPort : "-"}</b>.
        </small>

        <label htmlFor="device-select">Output Device</label>
        <select
          id="device-select"
          value={selectedDevice}
          onChange={(event) => setSelectedDevice(event.currentTarget.value)}
        >
          {outputDevices.length === 0 ? (
            <option value="">Default system output</option>
          ) : (
            outputDevices.map((device) => (
              <option key={device} value={device}>
                {device}
              </option>
            ))
          )}
        </select>

        <div className="button-row">
          <button
            className="primary"
            type="button"
            onClick={handleStart}
            disabled={status.running}
          >
            Start Receiver
          </button>
          <button type="button" onClick={handleStop} disabled={!status.running}>
            Stop Receiver
          </button>
        </div>
      </section>

      <section className="glass-card">
        <h2>Receiver Tuning (Experimental)</h2>
        <div className="settings-grid">
          <div>
            <label htmlFor="jitter-startup-packets">Jitter Startup Packets</label>
            <input
              id="jitter-startup-packets"
              value={jitterStartupPackets}
              onChange={(event) => setJitterStartupPackets(event.currentTarget.value)}
              placeholder="4"
              inputMode="numeric"
              disabled={status.running}
            />
            <small>
              Lower = lower latency, higher = smoother under unstable Wi-Fi.
            </small>
          </div>
          <div>
            <label htmlFor="jitter-max-pending">Jitter Max Pending Packets</label>
            <input
              id="jitter-max-pending"
              value={jitterMaxPendingPackets}
              onChange={(event) => setJitterMaxPendingPackets(event.currentTarget.value)}
              placeholder="32"
              inputMode="numeric"
              disabled={status.running}
            />
            <small>
              Safety window for out-of-order packets before silence insertion.
            </small>
          </div>
          <div>
            <label htmlFor="max-buffer-ms">Max Output Buffer (ms)</label>
            <input
              id="max-buffer-ms"
              value={maxBufferMs}
              onChange={(event) => setMaxBufferMs(event.currentTarget.value)}
              placeholder="5000"
              inputMode="numeric"
              disabled={status.running}
            />
            <small>
              Higher values prevent crackling on bad networks but increase delay.
            </small>
          </div>
        </div>
      </section>

      <section className="glass-card">
        <h2>Security & Pairing</h2>
        <label className="switch-row">
          <input
            type="checkbox"
            checked={secureMode}
            onChange={(event) => setSecureMode(event.currentTarget.checked)}
            disabled={status.running}
          />
          Secure mode (ChaCha20-Poly1305)
        </label>
        <label htmlFor="pair-code">Pair Code</label>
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
            Regenerate
          </button>
        </div>
        <small>Use this same code on the mobile app before starting stream.</small>
      </section>

      <section className="glass-card">
        <h2>Desktop IPs</h2>
        <div className="chip-row">
          {localIps.map((ip) => (
            <span key={ip} className="chip">
              {ip}
            </span>
          ))}
        </div>
      </section>

      <section className="glass-card">
        <h2>Connected Phone</h2>
        {status.connectedPhone ? (
          <>
            <div className="chip-row">
              <span
                className={`chip ${
                  status.connectedPhone.connected ? "chip-live" : "chip-warn"
                }`}
              >
                {status.connectedPhone.connected
                  ? "Connected"
                  : `Signal lost (${Math.round(status.connectedPhone.lastSeenMs / 1000)}s ago)`}
              </span>
              <span className="chip">
                {status.connectedPhone.deviceName || "Android phone"}
              </span>
              <span className="chip">
                {status.connectedPhone.ip}:{status.connectedPhone.sourcePort}
              </span>
              <span className="chip">
                {status.connectedPhone.sampleRate / 1000} kHz •{" "}
                {status.connectedPhone.channels === 1 ? "Mono" : "Stereo"}
              </span>
              <span className="chip">
                {status.connectedPhone.encrypted ? "Encrypted" : "Unencrypted"}
              </span>
              <span className="chip">
                Session: {status.connectedPhone.sessionId}
              </span>
            </div>
          </>
        ) : status.running ? (
          <p>
            Waiting for phone connection on UDP {Number.isFinite(parsedPort) ? parsedPort : "-"}…
            {status.packetsReceived === 0 &&
            firewallStatus &&
            (firewallStatus.status === "warning" || firewallStatus.status === "blocked")
              ? " No packets received yet — check Windows Firewall below."
              : ""}
          </p>
        ) : (
          <p>Start receiver to accept phone connections.</p>
        )}
      </section>

      <section className="glass-card">
        <h2>Windows Firewall &amp; Diagnostics</h2>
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
              ? "Checking…"
              : firewallStatus?.status === "ok"
                ? "Allowed"
                : firewallStatus?.status === "blocked"
                  ? "Blocked"
                  : firewallStatus?.status === "warning"
                    ? "Needs Rule"
                    : "Unknown"}
          </span>
          <span className="chip">
            Network: {firewallStatus?.networkCategory ?? "-"}
          </span>
          <span className="chip">
            Ports: UDP {Number.isFinite(parsedPort) ? parsedPort : "-"} /{" "}
            {Number.isFinite(discoveryPort) ? discoveryPort : "-"}
          </span>
        </div>
        <p>
          {firewallStatus?.summary ??
            "Checking Windows Firewall status for UDP audio and discovery ports…"}
        </p>
        <div className="button-row" style={{ marginTop: 12 }}>
          <button
            type="button"
            onClick={() => void checkFirewall(parsedPort)}
            disabled={checkingFirewall || configuringFirewall}
          >
            {checkingFirewall ? "Checking…" : "Re-check Firewall"}
          </button>
          <button
            className="primary"
            type="button"
            onClick={() => void handleConfigureFirewall()}
            disabled={configuringFirewall || firewallStatus?.status === "unknown"}
          >
            {configuringFirewall
              ? "Waiting for UAC…"
              : "Allow in Firewall (Admin)"}
          </button>
        </div>
        {firewallStatus?.fixCommand ? (
          <details className="fw-details">
            <summary>Manual PowerShell command (Admin)</summary>
            <code className="code-box">{firewallStatus.fixCommand}</code>
          </details>
        ) : null}
      </section>

      <section className="glass-card">
        <h2>Receiver Status</h2>
        <div className="chip-row">
          <span className={`chip ${status.running ? "chip-live" : ""}`}>
            {status.running ? "Live" : "Idle"}
          </span>
          <span className="chip">Packets In: {status.packetsReceived}</span>
          <span className="chip">Discovery Pings: {status.discoveryRequests}</span>
          <span className="chip">Packets Dropped: {status.packetsDropped}</span>
          <span className="chip">Samples Dropped: {status.droppedSamples}</span>
          <span className="chip">Decrypt Failures: {status.decryptFailures}</span>
          <span className="chip">Parse Errors: {status.parseErrors}</span>
          <span className="chip">Output: {selectedDeviceLabel}</span>
          <span className="chip">
            Jitter: {jitterStartupPackets}/{jitterMaxPendingPackets}
          </span>
          <span className="chip">Buffer: {maxBufferMs} ms</span>
        </div>
        <p>{notice}</p>
        {status.lastError ? <p className="error">{status.lastError}</p> : null}
        {error ? <p className="error">{error}</p> : null}
      </section>
    </main>
  );
}

export default App;
