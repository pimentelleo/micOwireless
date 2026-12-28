use chacha20poly1305::aead::rand_core::RngCore;
use chacha20poly1305::aead::{Aead, OsRng};
use chacha20poly1305::{ChaCha20Poly1305, KeyInit, Nonce};
use cpal::traits::{DeviceTrait, HostTrait, StreamTrait};
use cpal::{SampleFormat, StreamConfig};
use rusty_opus::OpusDecoder;
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::collections::{BTreeMap, HashMap, VecDeque};
use std::io::{Read, Write};
use std::net::{IpAddr, Ipv4Addr, TcpListener, TcpStream, UdpSocket};
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, AtomicU16, AtomicU32, AtomicUsize, Ordering};
use std::sync::mpsc::{self, Receiver, SyncSender};
use std::sync::{Arc, Mutex};
use std::thread::{self, JoinHandle};
use std::time::{Duration, Instant};
use tauri::menu::{MenuBuilder, MenuItem};
use tauri::tray::{MouseButton, MouseButtonState, TrayIcon, TrayIconBuilder, TrayIconEvent};
use tauri::{AppHandle, Manager, WindowEvent};

const DEFAULT_MAX_BUFFER_SAMPLES: usize = 14_400;
const MIN_BUFFER_SAMPLES: usize = 4_800;
const MAX_BUFFER_SAMPLES: usize = 480_000;
const UDP_PACKET_SIZE: usize = 65_535;
const DISCOVERY_PORT_OFFSET: u16 = 1;
const RECEIVER_SAMPLE_RATE: u32 = 48_000;
const DEFAULT_MAX_BUFFER_MS: u32 = 300;
const DEFAULT_GAIN_PERCENT: u32 = 100;
const MAX_GAIN_PERCENT: u32 = 200;
const DEFAULT_PORT: u16 = 49_000;
#[cfg(all(target_os = "windows", not(feature = "ms-store")))]
const VBCABLE_FALLBACK_URL: &str =
    "https://download.vb-audio.com/Download_CABLE/VBCABLE_Driver_Pack46.zip";
const SINGLE_INSTANCE_ADDR: &str = "127.0.0.1:49199";
#[cfg(all(target_os = "windows", not(feature = "ms-store")))]
const AUTOSTART_REG_KEY: &str = r"HKCU\Software\Microsoft\Windows\CurrentVersion\Run";
#[cfg(all(target_os = "windows", not(feature = "ms-store")))]
const AUTOSTART_VALUE_NAME: &str = "micOwireless Desktop";

const PROTOCOL_NAME: &str = "mow2";
const PROTOCOL_MAGIC: [u8; 4] = *b"MOW2";
const PROTOCOL_VERSION: u8 = 2;
const PROTOCOL_HEADER_LEN: usize = 28;
const PROTOCOL_FLAG_ENCRYPTED: u8 = 0x01;
const PROTOCOL_PAYLOAD_PCM16: u16 = 1;
const PROTOCOL_PAYLOAD_OPUS: u16 = 2;
const OPUS_MAX_FRAME_SIZE: usize = 5760;
const DEFAULT_OPUS_FRAME_SAMPLES: usize = 960;

const DEFAULT_JITTER_STARTUP_PACKETS: usize = 4;
const DEFAULT_JITTER_MAX_PENDING: usize = 32;
const MIN_JITTER_STARTUP_PACKETS: usize = 1;
const MAX_JITTER_STARTUP_PACKETS: usize = 24;
const MIN_JITTER_MAX_PENDING_PACKETS: usize = 4;
const MAX_JITTER_MAX_PENDING_PACKETS: usize = 256;
const DEFAULT_PACKET_SAMPLES: usize = 480;

const CONNECTED_TIMEOUT: Duration = Duration::from_secs(3);

#[derive(Clone)]
struct ConnectedClientState {
    ip: String,
    source_port: u16,
    device_name: Option<String>,
    session_id: u64,
    sample_rate: u32,
    channels: u16,
    encrypted: bool,
    codec: &'static str,
    last_packet_at: Instant,
}

#[derive(Default)]
struct RuntimeMetrics {
    packets_received: AtomicUsize,
    packets_dropped: AtomicUsize,
    dropped_samples: AtomicUsize,
    decrypt_failures: AtomicUsize,
    parse_errors: AtomicUsize,
    discovery_requests: AtomicUsize,
    audio_level_milli: AtomicU32,
    output_sample_rate: AtomicU32,
    output_channels: AtomicU16,
    last_rtt_ms: AtomicU32,
    has_rtt: AtomicBool,
    known_device_names: Mutex<HashMap<String, String>>,
    connected_client: Mutex<Option<ConnectedClientState>>,
    last_error: Mutex<Option<String>>,
}

struct AudioRuntime {
    stop: Arc<AtomicBool>,
    worker: JoinHandle<()>,
    udp_worker: JoinHandle<()>,
    discovery_worker: JoinHandle<()>,
    metrics: Arc<RuntimeMetrics>,
    active_bind_ip: Option<String>,
    active_bind_interface: Option<String>,
}

struct TrayHandles {
    tray: TrayIcon,
    open_item: MenuItem<tauri::Wry>,
    toggle_receiver_item: MenuItem<tauri::Wry>,
    toggle_mute_item: MenuItem<tauri::Wry>,
    quit_item: MenuItem<tauri::Wry>,
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq, Eq)]
#[serde(rename_all = "camelCase", default)]
struct DesktopSettings {
    port: u16,
    selected_device: String,
    selected_interface: String,
    host_id: String,
    secure_mode: bool,
    pair_code: String,
    jitter_startup_packets: usize,
    jitter_max_pending_packets: usize,
    max_buffer_ms: u32,
    gain_percent: u32,
    auto_start_receiver: bool,
    close_to_tray: bool,
    start_minimized: bool,
    language: String,
    theme: String,
}

impl Default for DesktopSettings {
    fn default() -> Self {
        Self {
            port: DEFAULT_PORT,
            selected_device: String::new(),
            selected_interface: String::new(),
            host_id: String::new(),
            secure_mode: true,
            pair_code: String::new(),
            jitter_startup_packets: DEFAULT_JITTER_STARTUP_PACKETS,
            jitter_max_pending_packets: DEFAULT_JITTER_MAX_PENDING,
            max_buffer_ms: DEFAULT_MAX_BUFFER_MS,
            gain_percent: DEFAULT_GAIN_PERCENT,
            auto_start_receiver: false,
            close_to_tray: true,
            start_minimized: false,
            language: String::from("auto"),
            theme: String::from("auto"),
        }
    }
}

impl DesktopSettings {
    fn normalized(mut self) -> Self {
        if self.port == 0 || self.port == u16::MAX {
            self.port = DEFAULT_PORT;
        }
        self.selected_interface = self.selected_interface.trim().to_string();
        let trimmed_host_id = self.host_id.trim();
        if trimmed_host_id.len() < 16 || !trimmed_host_id.bytes().all(|b| b.is_ascii_hexdigit()) {
            self.host_id = generate_host_id();
        } else {
            self.host_id = trimmed_host_id.to_ascii_lowercase();
        }
        self.pair_code = self.pair_code.trim().to_string();
        if self.pair_code.len() < 6 {
            self.pair_code = generate_pair_code(8);
        }
        self.jitter_startup_packets = self
            .jitter_startup_packets
            .clamp(MIN_JITTER_STARTUP_PACKETS, MAX_JITTER_STARTUP_PACKETS);
        self.jitter_max_pending_packets = self
            .jitter_max_pending_packets
            .clamp(MIN_JITTER_MAX_PENDING_PACKETS, MAX_JITTER_MAX_PENDING_PACKETS);
        if self.jitter_startup_packets > self.jitter_max_pending_packets {
            self.jitter_startup_packets = self.jitter_max_pending_packets;
        }
        self.max_buffer_ms = self.max_buffer_ms.clamp(100, 10_000);
        self.gain_percent = self.gain_percent.min(MAX_GAIN_PERCENT);
        if self.language != "auto" && self.language != "en" && self.language != "pt-BR" {
            self.language = String::from("auto");
        }
        if self.theme != "auto" && self.theme != "light" && self.theme != "dark" {
            self.theme = String::from("auto");
        }
        self
    }

    fn to_receiver_config(&self) -> ReceiverConfig {
        let max_buffer_samples = (((u64::from(RECEIVER_SAMPLE_RATE)
            * u64::from(self.max_buffer_ms))
            / 1000) as usize)
            .clamp(MIN_BUFFER_SAMPLES, MAX_BUFFER_SAMPLES);
        ReceiverConfig {
            port: self.port,
            device_name: {
                let trimmed = self.selected_device.trim();
                if trimmed.is_empty() {
                    None
                } else {
                    Some(trimmed.to_string())
                }
            },
            selected_interface: {
                let trimmed = self.selected_interface.trim();
                if trimmed.is_empty() || trimmed.eq_ignore_ascii_case("auto") {
                    None
                } else {
                    Some(trimmed.to_string())
                }
            },
            host_id: self.host_id.clone(),
            host_name: resolve_host_name(),
            secure_mode: self.secure_mode,
            pair_code: if self.secure_mode {
                Some(self.pair_code.trim().to_string())
            } else {
                None
            },
            jitter_startup_packets: self.jitter_startup_packets,
            jitter_max_pending_packets: self.jitter_max_pending_packets,
            max_buffer_samples,
        }
    }
}

struct AppState {
    runtime: Mutex<Option<AudioRuntime>>,
    last_error: Mutex<Option<String>>,
    muted: Arc<AtomicBool>,
    gain_percent: Arc<AtomicU32>,
    quitting: AtomicBool,
    system_is_pt: AtomicBool,
    settings: Mutex<DesktopSettings>,
    settings_path: Mutex<Option<PathBuf>>,
    tray: Mutex<Option<TrayHandles>>,
}

impl Default for AppState {
    fn default() -> Self {
        Self {
            runtime: Mutex::new(None),
            last_error: Mutex::new(None),
            muted: Arc::new(AtomicBool::new(false)),
            gain_percent: Arc::new(AtomicU32::new(DEFAULT_GAIN_PERCENT)),
            quitting: AtomicBool::new(false),
            system_is_pt: AtomicBool::new(false),
            settings: Mutex::new(DesktopSettings::default()),
            settings_path: Mutex::new(None),
            tray: Mutex::new(None),
        }
    }
}

#[derive(Clone)]
struct ReceiverConfig {
    port: u16,
    device_name: Option<String>,
    selected_interface: Option<String>,
    host_id: String,
    host_name: String,
    secure_mode: bool,
    pair_code: Option<String>,
    jitter_startup_packets: usize,
    jitter_max_pending_packets: usize,
    max_buffer_samples: usize,
}

#[derive(Clone)]
struct DiscoveryConfig {
    port: u16,
    secure_mode: bool,
    pair_code: Option<String>,
    host_id: String,
    host_name: String,
    bind_ip: Option<Ipv4Addr>,
}

#[derive(Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
struct ReceiverTuning {
    jitter_startup_packets: usize,
    jitter_max_pending_packets: usize,
    max_buffer_samples: usize,
}

impl Default for ReceiverTuning {
    fn default() -> Self {
        Self {
            jitter_startup_packets: DEFAULT_JITTER_STARTUP_PACKETS,
            jitter_max_pending_packets: DEFAULT_JITTER_MAX_PENDING,
            max_buffer_samples: DEFAULT_MAX_BUFFER_SAMPLES,
        }
    }
}

impl ReceiverTuning {
    fn validate(&self) -> Result<(), String> {
        if !(MIN_JITTER_STARTUP_PACKETS..=MAX_JITTER_STARTUP_PACKETS)
            .contains(&self.jitter_startup_packets)
        {
            return Err(format!(
                "Jitter startup packets must be between {MIN_JITTER_STARTUP_PACKETS} and {MAX_JITTER_STARTUP_PACKETS}.",
            ));
        }
        if !(MIN_JITTER_MAX_PENDING_PACKETS..=MAX_JITTER_MAX_PENDING_PACKETS)
            .contains(&self.jitter_max_pending_packets)
        {
            return Err(format!(
                "Jitter max pending packets must be between {MIN_JITTER_MAX_PENDING_PACKETS} and {MAX_JITTER_MAX_PENDING_PACKETS}.",
            ));
        }
        if self.jitter_startup_packets > self.jitter_max_pending_packets {
            return Err(String::from(
                "Jitter startup packets cannot exceed jitter max pending packets.",
            ));
        }
        if !(MIN_BUFFER_SAMPLES..=MAX_BUFFER_SAMPLES).contains(&self.max_buffer_samples) {
            return Err(format!(
                "Output buffer samples must be between {MIN_BUFFER_SAMPLES} and {MAX_BUFFER_SAMPLES}.",
            ));
        }
        Ok(())
    }
}

#[derive(Serialize, Clone)]
#[serde(rename_all = "camelCase")]
struct ConnectedPhone {
    connected: bool,
    ip: String,
    source_port: u16,
    device_name: Option<String>,
    session_id: String,
    sample_rate: u32,
    channels: u16,
    encrypted: bool,
    codec: String,
    last_seen_ms: u64,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct ReceiverStatus {
    running: bool,
    muted: bool,
    gain_percent: u32,
    audio_level: f32,
    output_sample_rate: u32,
    output_channels: u16,
    latency_ms: Option<u32>,
    packets_received: usize,
    packets_dropped: usize,
    dropped_samples: usize,
    decrypt_failures: usize,
    parse_errors: usize,
    discovery_requests: usize,
    active_bind_ip: Option<String>,
    active_bind_interface: Option<String>,
    connected_phone: Option<ConnectedPhone>,
    last_error: Option<String>,
}

#[derive(Serialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
struct VirtualAudioStatus {
    has_virtual_device: bool,
    recommended_device: Option<String>,
    detected_virtual_devices: Vec<String>,
    default_output_device: Option<String>,
    default_is_virtual: bool,
}

#[derive(Serialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
struct VbCableInstallResult {
    virtual_audio: VirtualAudioStatus,
    previous_default_device: Option<String>,
    default_changed_to_virtual: bool,
    reboot_recommended: bool,
    download_url: String,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct FirewallStatus {
    status: String,
    reason_code: String,
    network_category: String,
    firewall_enabled: bool,
    has_allow_rule: bool,
    has_block_rule: bool,
    audio_port: u16,
    discovery_port: u16,
    summary: String,
    fix_command: String,
}

#[derive(Serialize, Clone, Debug, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
struct NetworkInterfaceInfo {
    name: String,
    ip: String,
}

#[derive(Serialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
struct HostInfo {
    host_id: String,
    host_name: String,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct DiscoveryResponse {
    kind: &'static str,
    protocol: &'static str,
    host_id: String,
    name: String,
    port: u16,
    secure_required: bool,
    #[serde(skip_serializing_if = "Option::is_none")]
    preferred_ip: Option<String>,
    ips: Vec<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    proof: Option<String>,
}

#[derive(Debug)]
enum PacketError {
    Parse(String),
    Decrypt(String),
}

enum AudioFrame {
    Pcm16(Vec<f32>),
    Opus(Vec<u8>),
}

struct StreamPacket {
    sequence: u32,
    session_id: u64,
    sample_rate: u32,
    channels: u16,
    encrypted: bool,
    payload_format: u16,
    frame: AudioFrame,
}

struct IncomingPacket {
    raw: Vec<u8>,
    source_ip: String,
    source_port: u16,
}

struct JitterBuffer {
    pending: BTreeMap<u32, AudioFrame>,
    expected_sequence: Option<u32>,
    startup_packets: usize,
    max_pending: usize,
    last_packet_frames: usize,
}

fn is_sequence_older(seq: u32, expected: u32) -> bool {
    (seq.wrapping_sub(expected) as i32) < 0
}

fn earliest_sequence<T>(pending: &BTreeMap<u32, T>) -> Option<u32> {
    let mut iter = pending.keys().copied();
    let mut best = iter.next()?;
    for seq in iter {
        if is_sequence_older(seq, best) {
            best = seq;
        }
    }
    Some(best)
}

impl JitterBuffer {
    fn new(startup_packets: usize, max_pending: usize) -> Self {
        Self {
            pending: BTreeMap::new(),
            expected_sequence: None,
            startup_packets,
            max_pending,
            last_packet_frames: DEFAULT_OPUS_FRAME_SAMPLES,
        }
    }

    fn reset(&mut self) {
        self.pending.clear();
        self.expected_sequence = None;
        self.last_packet_frames = DEFAULT_OPUS_FRAME_SAMPLES;
    }

    fn push_frame<F>(
        &mut self,
        sequence: u32,
        frame: AudioFrame,
        channels: usize,
        output: &mut VecDeque<f32>,
        metrics: &RuntimeMetrics,
        mut process_fn: F,
    ) where
        F: FnMut(Option<AudioFrame>, usize) -> Vec<f32>,
    {
        if let Some(expected) = self.expected_sequence {
            if is_sequence_older(sequence, expected) {
                metrics.packets_dropped.fetch_add(1, Ordering::Relaxed);
                return;
            }
        }

        if self.pending.contains_key(&sequence) {
            return;
        }

        if let AudioFrame::Pcm16(ref samples) = frame {
            let frames = (samples.len() / channels.max(1)).max(1);
            self.last_packet_frames = frames;
        }
        self.pending.insert(sequence, frame);

        if self.expected_sequence.is_none() && self.pending.len() >= self.startup_packets {
            self.expected_sequence = earliest_sequence(&self.pending);
        }

        while let Some(expected) = self.expected_sequence {
            if let Some(queued_frame) = self.pending.remove(&expected) {
                let decoded = process_fn(Some(queued_frame), self.last_packet_frames);
                let frame_count = decoded.len() / channels.max(1);
                if frame_count > 0 {
                    self.last_packet_frames = frame_count;
                }
                output.extend(decoded);
                self.expected_sequence = Some(expected.wrapping_add(1));
                continue;
            }

            let mut max_ahead: usize = 0;
            let mut earliest_forward: Option<(usize, u32)> = None;
            for &seq in self.pending.keys() {
                let diff = seq.wrapping_sub(expected);
                if (diff as i32) > 0 {
                    let ahead = diff as usize;
                    if ahead > max_ahead {
                        max_ahead = ahead;
                    }
                    if earliest_forward.is_none_or(|(best_gap, _)| ahead < best_gap) {
                        earliest_forward = Some((ahead, seq));
                    }
                }
            }

            if self.pending.len() > self.max_pending || max_ahead > self.max_pending {
                if let Some((gap, target_seq)) = earliest_forward {
                    if gap > self.max_pending * 2 {
                        let concealed =
                            process_fn(None, self.last_packet_frames.max(DEFAULT_PACKET_SAMPLES));
                        output.extend(concealed);
                        metrics.packets_dropped.fetch_add(gap, Ordering::Relaxed);
                        self.expected_sequence = Some(target_seq);
                        continue;
                    }
                }

                let concealed =
                    process_fn(None, self.last_packet_frames.max(DEFAULT_PACKET_SAMPLES));
                output.extend(concealed);
                metrics.packets_dropped.fetch_add(1, Ordering::Relaxed);
                self.expected_sequence = Some(expected.wrapping_add(1));
                continue;
            }
            break;
        }

        if self.pending.len() > self.max_pending * 3 {
            while self.pending.len() > self.max_pending {
                let drop_key = if let Some(expected) = self.expected_sequence {
                    self.pending
                        .keys()
                        .copied()
                        .min_by_key(|seq| seq.wrapping_sub(expected))
                } else {
                    earliest_sequence(&self.pending)
                };
                if let Some(first_seq) = drop_key {
                    self.pending.remove(&first_seq);
                    metrics.packets_dropped.fetch_add(1, Ordering::Relaxed);
                } else {
                    break;
                }
            }
        }
    }

    #[cfg(test)]
    fn push_packet(
        &mut self,
        sequence: u32,
        samples: Vec<f32>,
        output: &mut VecDeque<f32>,
        metrics: &RuntimeMetrics,
    ) {
        self.push_frame(
            sequence,
            AudioFrame::Pcm16(samples),
            1,
            output,
            metrics,
            |maybe_frame, missing_frames| match maybe_frame {
                Some(AudioFrame::Pcm16(s)) => s,
                Some(AudioFrame::Opus(_)) => Vec::new(),
                None => vec![0.0; missing_frames],
            },
        );
    }
}

#[derive(Default)]
struct ResamplerState {
    prev_frame: Vec<f32>,
    phase: f64,
    last_in_channels: usize,
    last_in_rate: u32,
    last_out_channels: usize,
    last_out_rate: u32,
}

impl ResamplerState {
    fn reset(&mut self) {
        self.prev_frame.clear();
        self.phase = 0.0;
        self.last_in_channels = 0;
        self.last_in_rate = 0;
        self.last_out_channels = 0;
        self.last_out_rate = 0;
    }

    fn process(
        &mut self,
        input: &[f32],
        in_channels: usize,
        in_rate: u32,
        out_channels: usize,
        out_rate: u32,
    ) -> Vec<f32> {
        if input.is_empty() || in_channels == 0 || out_channels == 0 || in_rate == 0 || out_rate == 0
        {
            return Vec::new();
        }
        let in_frames = input.len() / in_channels;
        if in_frames == 0 {
            return Vec::new();
        }

        if self.last_in_channels != in_channels
            || self.last_in_rate != in_rate
            || self.last_out_channels != out_channels
            || self.last_out_rate != out_rate
        {
            self.reset();
            self.last_in_channels = in_channels;
            self.last_in_rate = in_rate;
            self.last_out_channels = out_channels;
            self.last_out_rate = out_rate;
        }

        if in_rate == out_rate {
            let mut out = Vec::with_capacity(in_frames * out_channels);
            for frame_idx in 0..in_frames {
                let start = frame_idx * in_channels;
                push_mapped_frame(&input[start..start + in_channels], out_channels, &mut out);
            }
            let last_start = (in_frames - 1) * in_channels;
            self.prev_frame.clear();
            self.prev_frame
                .extend_from_slice(&input[last_start..last_start + in_channels]);
            self.phase = 0.0;
            return out;
        }

        let has_prev = self.prev_frame.len() == in_channels;
        let total_frames = in_frames + usize::from(has_prev);
        if total_frames < 2 {
            self.prev_frame.clear();
            self.prev_frame.extend_from_slice(&input[..in_channels]);
            self.phase = 0.0;
            return Vec::new();
        }

        let frame_at = |idx: usize| -> &[f32] {
            if has_prev {
                if idx == 0 {
                    &self.prev_frame
                } else {
                    let s = (idx - 1) * in_channels;
                    &input[s..s + in_channels]
                }
            } else {
                let s = idx * in_channels;
                &input[s..s + in_channels]
            }
        };

        let last_idx = total_frames - 1;
        let step = f64::from(in_rate) / f64::from(out_rate);
        let estimated_frames = ((last_idx as f64 - self.phase).max(0.0) / step).ceil() as usize + 1;
        let mut out = Vec::with_capacity(estimated_frames * out_channels);
        let mut interp = vec![0.0_f32; in_channels];

        let mut pos = self.phase.max(0.0);
        while pos < last_idx as f64 {
            let i0 = pos.floor() as usize;
            let i1 = (i0 + 1).min(last_idx);
            let frac = (pos - i0 as f64) as f32;
            let f0 = frame_at(i0);
            let f1 = frame_at(i1);
            for ch in 0..in_channels {
                interp[ch] = f0[ch] + (f1[ch] - f0[ch]) * frac;
            }
            push_mapped_frame(&interp, out_channels, &mut out);
            pos += step;
        }

        self.phase = (pos - last_idx as f64).max(0.0);
        let last_start = (in_frames - 1) * in_channels;
        self.prev_frame.clear();
        self.prev_frame
            .extend_from_slice(&input[last_start..last_start + in_channels]);
        out
    }
}

fn push_mapped_frame(src: &[f32], out_channels: usize, out: &mut Vec<f32>) {
    let in_channels = src.len();
    if in_channels == out_channels {
        out.extend_from_slice(src);
    } else if in_channels == 1 {
        let sample = src[0];
        for _ in 0..out_channels {
            out.push(sample);
        }
    } else if out_channels == 1 {
        let sum: f32 = src.iter().copied().sum();
        out.push(sum / in_channels as f32);
    } else {
        for ch in 0..out_channels {
            let sample = if ch < in_channels { src[ch] } else { 0.0 };
            out.push(sample);
        }
    }
}

#[cfg(test)]
fn convert_and_resample_interleaved(
    input: &[f32],
    in_channels: usize,
    in_rate: u32,
    out_channels: usize,
    out_rate: u32,
) -> Vec<f32> {
    let mut state = ResamplerState::default();
    state.process(input, in_channels, in_rate, out_channels, out_rate)
}

fn generate_pair_code(length: usize) -> String {
    const ALPHABET: &[u8] = b"ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    let mut bytes = vec![0_u8; length];
    OsRng.fill_bytes(&mut bytes);
    bytes
        .into_iter()
        .map(|b| ALPHABET[(b as usize) % ALPHABET.len()] as char)
        .collect()
}

fn to_hex_lower(bytes: &[u8]) -> String {
    const HEX: &[u8; 16] = b"0123456789abcdef";
    let mut out = String::with_capacity(bytes.len() * 2);
    for &b in bytes {
        out.push(HEX[(b >> 4) as usize] as char);
        out.push(HEX[(b & 0x0f) as usize] as char);
    }
    out
}

fn generate_host_id() -> String {
    let mut bytes = [0_u8; 16];
    OsRng.fill_bytes(&mut bytes);
    to_hex_lower(&bytes)
}

fn resolve_host_name() -> String {
    let candidate = std::env::var("COMPUTERNAME")
        .or_else(|_| std::env::var("HOSTNAME"))
        .ok()
        .map(|value| value.trim().chars().take(64).collect::<String>())
        .unwrap_or_default();
    if candidate.is_empty() {
        String::from("micOwireless Desktop")
    } else {
        candidate
    }
}

fn compute_discovery_proof(pair_code: &str, host_id: &str, port: u16, nonce: &str) -> String {
    let key_bytes = pair_code.trim().as_bytes();
    let message = format!("mow2-discover-v1|{host_id}|{port}|{nonce}");

    let mut key_block = [0_u8; 64];
    if key_bytes.len() > 64 {
        let hashed = Sha256::digest(key_bytes);
        key_block[..32].copy_from_slice(&hashed);
    } else {
        key_block[..key_bytes.len()].copy_from_slice(key_bytes);
    }

    let mut ipad = [0x36_u8; 64];
    let mut opad = [0x5c_u8; 64];
    for i in 0..64 {
        ipad[i] ^= key_block[i];
        opad[i] ^= key_block[i];
    }

    let mut inner = Sha256::new();
    inner.update(ipad);
    inner.update(message.as_bytes());
    let inner_hash = inner.finalize();

    let mut outer = Sha256::new();
    outer.update(opad);
    outer.update(inner_hash);
    let mac = outer.finalize();
    to_hex_lower(&mac)
}

fn resolve_settings_path(app: &AppHandle) -> Option<PathBuf> {
    if is_portable_mode() {
        if let Some(dir) = std::env::current_exe()
            .ok()
            .and_then(|path| path.parent().map(PathBuf::from))
        {
            return Some(dir.join("settings.json"));
        }
    }
    app.path()
        .app_config_dir()
        .ok()
        .map(|dir| dir.join("settings.json"))
}

fn load_settings_from_path(path: Option<&PathBuf>) -> DesktopSettings {
    let loaded = path
        .and_then(|p| std::fs::read_to_string(p).ok())
        .and_then(|raw| serde_json::from_str::<DesktopSettings>(&raw).ok())
        .unwrap_or_default();
    loaded.normalized()
}

fn save_settings_to_path(path: Option<&PathBuf>, settings: &DesktopSettings) -> Result<(), String> {
    let Some(path) = path else {
        return Err(String::from("Could not determine settings file location."));
    };
    if let Some(parent) = path.parent() {
        std::fs::create_dir_all(parent)
            .map_err(|error| format!("Could not create settings directory: {error}"))?;
    }
    let json = serde_json::to_string_pretty(settings)
        .map_err(|error| format!("Could not serialize settings: {error}"))?;
    std::fs::write(path, json).map_err(|error| format!("Could not save settings: {error}"))
}

#[cfg(target_os = "windows")]
fn detect_system_is_pt() -> bool {
    use std::os::windows::process::CommandExt;
    use std::process::Command;

    const CREATE_NO_WINDOW: u32 = 0x0800_0000;
    if let Ok(output) = Command::new("powershell")
        .args(["-NoProfile", "-NonInteractive", "-Command", "(Get-UICulture).Name"])
        .creation_flags(CREATE_NO_WINDOW)
        .output()
    {
        if output.status.success() {
            let name = String::from_utf8_lossy(&output.stdout).trim().to_lowercase();
            return name.starts_with("pt");
        }
    }
    false
}

#[cfg(not(target_os = "windows"))]
fn detect_system_is_pt() -> bool {
    std::env::var("LC_ALL")
        .or_else(|_| std::env::var("LANG"))
        .map(|val| val.to_lowercase().starts_with("pt"))
        .unwrap_or(false)
}

fn resolve_is_pt(state: &AppState) -> bool {
    let lang = state
        .settings
        .lock()
        .ok()
        .map(|s| s.language.clone())
        .unwrap_or_else(|| String::from("auto"));
    match lang.as_str() {
        "pt-BR" => true,
        "en" => false,
        _ => state.system_is_pt.load(Ordering::Relaxed),
    }
}

fn is_receiver_alive(state: &AppState) -> bool {
    state
        .runtime
        .lock()
        .ok()
        .and_then(|guard| {
            guard
                .as_ref()
                .map(|rt| !rt.worker.is_finished() && !rt.discovery_worker.is_finished())
        })
        .unwrap_or(false)
}

fn refresh_tray_menu(state: &AppState) {
    let is_pt = resolve_is_pt(state);
    let running = is_receiver_alive(state);
    let muted = state.muted.load(Ordering::Relaxed);

    let (open_label, toggle_label, mute_label, quit_label, tooltip) = if is_pt {
        (
            "Abrir micOwireless",
            if running {
                "Parar Receptor"
            } else {
                "Iniciar Receptor"
            },
            if muted { "Ativar Microfone" } else { "Silenciar Microfone" },
            "Sair",
            if running && muted {
                "micOwireless Desktop — Ao vivo (Silenciado)"
            } else if running {
                "micOwireless Desktop — Ao vivo"
            } else {
                "micOwireless Desktop — Parado"
            },
        )
    } else {
        (
            "Open micOwireless",
            if running {
                "Stop Receiver"
            } else {
                "Start Receiver"
            },
            if muted { "Unmute Microphone" } else { "Mute Microphone" },
            "Quit",
            if running && muted {
                "micOwireless Desktop — Live (Muted)"
            } else if running {
                "micOwireless Desktop — Live"
            } else {
                "micOwireless Desktop — Idle"
            },
        )
    };

    if let Ok(guard) = state.tray.lock() {
        if let Some(handles) = guard.as_ref() {
            let _ = handles.open_item.set_text(open_label);
            let _ = handles.toggle_receiver_item.set_text(toggle_label);
            let _ = handles.toggle_mute_item.set_text(mute_label);
            let _ = handles.quit_item.set_text(quit_label);
            let _ = handles.tray.set_tooltip(Some(tooltip));
        }
    }
}

fn show_main_window(app: &AppHandle) {
    if let Some(window) = app.get_webview_window("main") {
        let _ = window.show();
        let _ = window.unminimize();
        let _ = window.set_focus();
    }
}

fn is_virtual_audio_device_name(name: &str) -> bool {
    let lower = name.to_lowercase();
    const PATTERNS: &[&str] = &[
        "cable input",
        "voicemeeter",
        "virtual audio cable",
        "steam streaming",
        "wave link",
        "steelseries sonar",
    ];
    PATTERNS.iter().any(|pattern| lower.contains(pattern))
}

fn classify_virtual_audio_devices(
    devices: &[String],
    default_device: Option<String>,
) -> VirtualAudioStatus {
    let detected_virtual_devices: Vec<String> = devices
        .iter()
        .filter(|name| is_virtual_audio_device_name(name))
        .cloned()
        .collect();
    let recommended_device = detected_virtual_devices
        .iter()
        .find(|name| name.to_lowercase().contains("cable input"))
        .cloned()
        .or_else(|| detected_virtual_devices.first().cloned());
    let default_is_virtual = default_device
        .as_deref()
        .is_some_and(is_virtual_audio_device_name);

    VirtualAudioStatus {
        has_virtual_device: !detected_virtual_devices.is_empty(),
        recommended_device,
        detected_virtual_devices,
        default_output_device: default_device,
        default_is_virtual,
    }
}

fn query_output_devices_and_default() -> Result<(Vec<String>, Option<String>), String> {
    let host = cpal::default_host();
    let default_output = host
        .default_output_device()
        .and_then(|device| device.name().ok());
    let devices = host
        .output_devices()
        .map_err(|error| format!("Could not query output devices: {error}"))?;

    let mut names = Vec::new();
    for device in devices {
        if let Ok(name) = device.name() {
            names.push(name);
        }
    }
    names.sort();
    names.dedup();
    Ok((names, default_output))
}

#[tauri::command]
fn list_output_devices() -> Result<Vec<String>, String> {
    let (names, _) = query_output_devices_and_default()?;
    Ok(names)
}

#[tauri::command]
fn check_virtual_audio() -> Result<VirtualAudioStatus, String> {
    let (devices, default_output) = query_output_devices_and_default()?;
    Ok(classify_virtual_audio_devices(&devices, default_output))
}

#[tauri::command]
async fn install_vb_cable() -> Result<VbCableInstallResult, String> {
    tauri::async_runtime::spawn_blocking(install_vb_cable_sync)
        .await
        .map_err(|error| format!("VB-CABLE install task failed: {error}"))?
}

#[cfg(all(target_os = "windows", not(feature = "ms-store")))]
fn install_vb_cable_sync() -> Result<VbCableInstallResult, String> {
    use std::os::windows::process::CommandExt;
    use std::process::Command;

    const CREATE_NO_WINDOW: u32 = 0x0800_0000;
    let previous_default_device = check_virtual_audio()
        .ok()
        .and_then(|status| status.default_output_device);

    let temp_dir = std::env::temp_dir().join(format!("micowireless-vbcable-{}", std::process::id()));
    let escaped_temp = temp_dir.to_string_lossy().replace('\'', "''");
    let script = format!(
        r#"
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
$fallbackUrl = '{VBCABLE_FALLBACK_URL}'
$downloadUrl = $fallbackUrl
try {{
  $html = (Invoke-WebRequest -Uri 'https://vb-audio.com/Cable/' -UseBasicParsing -TimeoutSec 15).Content
  $m = [regex]::Match($html, 'https://download\.vb-audio\.com/Download_CABLE/VBCABLE_Driver_Pack\d+\.zip', 'IgnoreCase')
  if ($m.Success -and $m.Value.StartsWith('https://download.vb-audio.com/')) {{
    $downloadUrl = $m.Value
  }}
}} catch {{
  $downloadUrl = $fallbackUrl
}}
$tempDir = '{escaped_temp}'
try {{
  if (Test-Path $tempDir) {{ Remove-Item -Recurse -Force $tempDir }}
  New-Item -ItemType Directory -Force -Path $tempDir | Out-Null
  $zipPath = Join-Path $tempDir 'vbcable.zip'
  Invoke-WebRequest -Uri $downloadUrl -OutFile $zipPath -UseBasicParsing -TimeoutSec 60
  Expand-Archive -Path $zipPath -DestinationPath $tempDir -Force
  $setup = Get-ChildItem -Path $tempDir -Filter 'VBCABLE_Setup_x64.exe' -Recurse | Select-Object -First 1
  if (-not $setup) {{
    $setup = Get-ChildItem -Path $tempDir -Filter 'VBCABLE_Setup.exe' -Recurse | Select-Object -First 1
  }}
  if (-not $setup) {{
    throw 'Could not locate VBCABLE_Setup_x64.exe in the downloaded package.'
  }}
  Start-Process -FilePath $setup.FullName -WorkingDirectory $setup.DirectoryName -Verb RunAs -Wait
}} finally {{
  if (Test-Path $tempDir) {{ Remove-Item -Recurse -Force $tempDir -ErrorAction SilentlyContinue }}
}}
Write-Output $downloadUrl
"#
    );

    let output = Command::new("powershell")
        .args(["-NoProfile", "-NonInteractive", "-Command", &script])
        .creation_flags(CREATE_NO_WINDOW)
        .output()
        .map_err(|error| format!("Could not launch VB-CABLE installer helper: {error}"))?;

    if !output.status.success() {
        let stderr = String::from_utf8_lossy(&output.stderr);
        return Err(format!("VB-CABLE setup failed or was canceled: {stderr}"));
    }

    let download_url = String::from_utf8_lossy(&output.stdout)
        .lines()
        .last()
        .map(str::trim)
        .filter(|line| line.starts_with("https://download.vb-audio.com/"))
        .unwrap_or(VBCABLE_FALLBACK_URL)
        .to_string();

    let virtual_audio = check_virtual_audio()?;
    let default_changed_to_virtual = virtual_audio.default_is_virtual
        && previous_default_device
            .as_deref()
            .map(|prev| !is_virtual_audio_device_name(prev))
            .unwrap_or(true);

    Ok(VbCableInstallResult {
        virtual_audio,
        previous_default_device,
        default_changed_to_virtual,
        reboot_recommended: true,
        download_url,
    })
}

#[cfg(all(target_os = "windows", feature = "ms-store"))]
fn install_vb_cable_sync() -> Result<VbCableInstallResult, String> {
    Err(String::from(
        "External installer downloads are disabled in the Microsoft Store build. Open vb-audio.com/Cable to install VB-CABLE.",
    ))
}

#[cfg(not(target_os = "windows"))]
fn install_vb_cable_sync() -> Result<VbCableInstallResult, String> {
    Err(String::from("Automated VB-CABLE setup is only supported on Windows."))
}

#[tauri::command]
fn is_store_build() -> bool {
    cfg!(feature = "ms-store")
}

#[tauri::command]
fn get_host_info(state: tauri::State<AppState>) -> Result<HostInfo, String> {
    let host_id = state
        .settings
        .lock()
        .map_err(|_| String::from("Settings lock poisoned."))?
        .host_id
        .clone();
    Ok(HostInfo {
        host_id,
        host_name: resolve_host_name(),
    })
}

fn ipv4_sort_rank(ip: &str) -> u8 {
    if ip.starts_with("192.168.") {
        0
    } else if ip.starts_with("10.") {
        1
    } else if let Some(rest) = ip.strip_prefix("172.") {
        let second = rest.split('.').next().and_then(|s| s.parse::<u8>().ok());
        if matches!(second, Some(16..=31)) {
            2
        } else {
            3
        }
    } else {
        3
    }
}

fn list_network_interfaces_internal() -> Vec<NetworkInterfaceInfo> {
    let mut items = Vec::<NetworkInterfaceInfo>::new();
    if let Ok(interfaces) = local_ip_address::list_afinet_netifas() {
        for (name, ip) in interfaces {
            if let IpAddr::V4(v4) = ip {
                if v4.is_loopback() || v4.is_link_local() {
                    continue;
                }
                let trimmed_name = name.trim().to_string();
                let ip_text = v4.to_string();
                if !items
                    .iter()
                    .any(|item| item.name == trimmed_name && item.ip == ip_text)
                {
                    items.push(NetworkInterfaceInfo {
                        name: trimmed_name,
                        ip: ip_text,
                    });
                }
            }
        }
    }
    items.sort_by(|a, b| {
        ipv4_sort_rank(&a.ip)
            .cmp(&ipv4_sort_rank(&b.ip))
            .then_with(|| a.name.to_lowercase().cmp(&b.name.to_lowercase()))
            .then_with(|| a.ip.cmp(&b.ip))
    });
    items
}

fn resolve_interface_ipv4_from_list(
    selected_interface: &str,
    interfaces: &[NetworkInterfaceInfo],
) -> Result<Option<(String, Ipv4Addr)>, String> {
    let trimmed = selected_interface.trim();
    if trimmed.is_empty() || trimmed.eq_ignore_ascii_case("auto") {
        return Ok(None);
    }
    let found = interfaces
        .iter()
        .find(|iface| iface.name == trimmed)
        .or_else(|| {
            interfaces
                .iter()
                .find(|iface| iface.name.eq_ignore_ascii_case(trimmed))
        });
    if let Some(iface) = found {
        let parsed = iface.ip.parse::<Ipv4Addr>().map_err(|error| {
            format!(
                "Invalid IPv4 address '{}' on interface '{}': {error}",
                iface.ip, iface.name
            )
        })?;
        Ok(Some((iface.name.clone(), parsed)))
    } else {
        Err(format!(
            "Selected network interface '{trimmed}' is currently unavailable (no IPv4 address). Refresh interfaces, switch to Automatic, or choose another interface."
        ))
    }
}

fn resolve_interface_ipv4(selected_interface: &str) -> Result<Option<(String, Ipv4Addr)>, String> {
    let interfaces = list_network_interfaces_internal();
    resolve_interface_ipv4_from_list(selected_interface, &interfaces)
}

#[tauri::command]
fn list_network_interfaces() -> Vec<NetworkInterfaceInfo> {
    list_network_interfaces_internal()
}

#[tauri::command]
fn open_windows_sound_settings() -> Result<(), String> {
    #[cfg(target_os = "windows")]
    {
        use std::os::windows::process::CommandExt;
        use std::process::Command;

        const CREATE_NO_WINDOW: u32 = 0x0800_0000;
        Command::new("cmd")
            .args(["/C", "start", "", "ms-settings:sound"])
            .creation_flags(CREATE_NO_WINDOW)
            .spawn()
            .map_err(|error| format!("Could not open Windows Sound Settings: {error}"))?;
        Ok(())
    }
    #[cfg(not(target_os = "windows"))]
    {
        Err(String::from("Sound Settings shortcut is only supported on Windows."))
    }
}

#[tauri::command]
fn load_settings(state: tauri::State<AppState>) -> Result<DesktopSettings, String> {
    let settings = state
        .settings
        .lock()
        .map_err(|_| String::from("Settings lock poisoned."))?
        .clone();
    Ok(settings)
}

#[tauri::command]
fn save_settings(
    mut settings: DesktopSettings,
    state: tauri::State<AppState>,
) -> Result<DesktopSettings, String> {
    let existing_host_id = state
        .settings
        .lock()
        .map_err(|_| String::from("Settings lock poisoned."))?
        .host_id
        .clone();
    if settings.host_id.trim().is_empty() && !existing_host_id.trim().is_empty() {
        settings.host_id = existing_host_id;
    }
    let normalized = settings.normalized();
    state
        .gain_percent
        .store(normalized.gain_percent, Ordering::Relaxed);
    let path = state
        .settings_path
        .lock()
        .map_err(|_| String::from("Settings path lock poisoned."))?
        .clone();
    save_settings_to_path(path.as_ref(), &normalized)?;
    {
        let mut guard = state
            .settings
            .lock()
            .map_err(|_| String::from("Settings lock poisoned."))?;
        *guard = normalized.clone();
    }
    refresh_tray_menu(&state);
    Ok(normalized)
}

#[tauri::command]
fn get_autostart() -> Result<bool, String> {
    #[cfg(all(target_os = "windows", not(feature = "ms-store")))]
    {
        use std::os::windows::process::CommandExt;
        use std::process::Command;

        const CREATE_NO_WINDOW: u32 = 0x0800_0000;
        let output = Command::new("reg")
            .args(["query", AUTOSTART_REG_KEY, "/v", AUTOSTART_VALUE_NAME])
            .creation_flags(CREATE_NO_WINDOW)
            .output()
            .map_err(|error| format!("Could not query Windows autostart: {error}"))?;
        Ok(output.status.success())
    }
    #[cfg(any(not(target_os = "windows"), feature = "ms-store"))]
    {
        Ok(false)
    }
}

#[tauri::command]
fn set_autostart(enabled: bool) -> Result<bool, String> {
    #[cfg(all(target_os = "windows", not(feature = "ms-store")))]
    {
        use std::os::windows::process::CommandExt;
        use std::process::Command;

        const CREATE_NO_WINDOW: u32 = 0x0800_0000;
        if enabled {
            let exe = std::env::current_exe()
                .map_err(|error| format!("Could not resolve executable path: {error}"))?;
            let command_value = format!("\"{}\" --autostart", exe.to_string_lossy());
            let output = Command::new("reg")
                .args([
                    "add",
                    AUTOSTART_REG_KEY,
                    "/v",
                    AUTOSTART_VALUE_NAME,
                    "/t",
                    "REG_SZ",
                    "/d",
                    &command_value,
                    "/f",
                ])
                .creation_flags(CREATE_NO_WINDOW)
                .output()
                .map_err(|error| format!("Could not enable Windows autostart: {error}"))?;
            if !output.status.success() {
                let stderr = String::from_utf8_lossy(&output.stderr);
                return Err(format!("Failed to write autostart entry: {stderr}"));
            }
            Ok(true)
        } else {
            let _ = Command::new("reg")
                .args([
                    "delete",
                    AUTOSTART_REG_KEY,
                    "/v",
                    AUTOSTART_VALUE_NAME,
                    "/f",
                ])
                .creation_flags(CREATE_NO_WINDOW)
                .output();
            Ok(false)
        }
    }
    #[cfg(any(not(target_os = "windows"), feature = "ms-store"))]
    {
        let _ = enabled;
        Ok(false)
    }
}

#[tauri::command]
fn open_windows_startup_settings() -> Result<(), String> {
    #[cfg(target_os = "windows")]
    {
        use std::os::windows::process::CommandExt;
        use std::process::Command;

        const CREATE_NO_WINDOW: u32 = 0x0800_0000;
        Command::new("cmd")
            .args(["/C", "start", "", "ms-settings:startupapps"])
            .creation_flags(CREATE_NO_WINDOW)
            .spawn()
            .map_err(|error| format!("Could not open Windows Startup Settings: {error}"))?;
        Ok(())
    }
    #[cfg(not(target_os = "windows"))]
    {
        Err(String::from("Windows Startup Settings is only available on Windows."))
    }
}

#[tauri::command]
fn set_muted(muted: bool, state: tauri::State<AppState>) -> Result<bool, String> {
    state.muted.store(muted, Ordering::Relaxed);
    refresh_tray_menu(&state);
    Ok(muted)
}

#[tauri::command]
fn set_gain(gain_percent: u32, state: tauri::State<AppState>) -> Result<u32, String> {
    let clamped = gain_percent.min(MAX_GAIN_PERCENT);
    state.gain_percent.store(clamped, Ordering::Relaxed);
    let path = state
        .settings_path
        .lock()
        .ok()
        .and_then(|guard| guard.clone());
    let updated = {
        let mut guard = state
            .settings
            .lock()
            .map_err(|_| String::from("Settings lock poisoned."))?;
        guard.gain_percent = clamped;
        guard.clone()
    };
    let _ = save_settings_to_path(path.as_ref(), &updated);
    Ok(clamped)
}

#[tauri::command]
fn prepare_for_exit(state: tauri::State<AppState>) -> Result<(), String> {
    state.quitting.store(true, Ordering::Relaxed);
    let _ = stop_receiver_internal(&state);
    Ok(())
}

#[tauri::command]
fn is_portable_mode() -> bool {
    std::env::current_exe()
        .ok()
        .and_then(|path| path.parent().map(|dir| dir.join("PORTABLE.txt").exists()))
        .unwrap_or(false)
}

#[tauri::command]
fn list_local_ipv4() -> Vec<String> {
    list_local_ipv4_internal()
}

fn take_finished_runtime(state: &AppState) -> Result<Option<AudioRuntime>, String> {
    let mut guard = state
        .runtime
        .lock()
        .map_err(|_| String::from("Receiver state lock poisoned."))?;
    let is_finished = guard
        .as_ref()
        .is_some_and(|rt| rt.worker.is_finished() || rt.discovery_worker.is_finished());
    if is_finished {
        Ok(guard.take())
    } else {
        Ok(None)
    }
}

fn cleanup_runtime(runtime: AudioRuntime, state: &AppState) {
    runtime.stop.store(true, Ordering::Relaxed);
    let last_error = runtime
        .metrics
        .last_error
        .lock()
        .ok()
        .and_then(|value| value.clone());
    if let Some(error) = last_error {
        if let Ok(mut state_error) = state.last_error.lock() {
            *state_error = Some(error);
        }
    }
    let _ = runtime.worker.join();
    let _ = runtime.udp_worker.join();
    let _ = runtime.discovery_worker.join();
}

fn start_receiver_internal(state: &AppState, config: ReceiverConfig) -> Result<(), String> {
    if config.port == 0 || config.port == u16::MAX {
        return Err(String::from("Port must be between 1 and 65534."));
    }
    if config.secure_mode {
        let code = config
            .pair_code
            .as_deref()
            .map(str::trim)
            .filter(|value| value.len() >= 6)
            .ok_or_else(|| String::from("Secure mode requires pair code with at least 6 chars."))?;
        if code.is_empty() {
            return Err(String::from("Secure mode requires a pair code."));
        }
    }
    ReceiverTuning {
        jitter_startup_packets: config.jitter_startup_packets,
        jitter_max_pending_packets: config.jitter_max_pending_packets,
        max_buffer_samples: config.max_buffer_samples,
    }
    .validate()?;

    if let Some(dead_runtime) = take_finished_runtime(state)? {
        cleanup_runtime(dead_runtime, state);
    }

    {
        let guard = state
            .runtime
            .lock()
            .map_err(|_| String::from("Receiver state lock poisoned."))?;
        if guard.is_some() {
            return Err(String::from("Receiver is already running."));
        }
    }

    if let Ok(mut state_error) = state.last_error.lock() {
        *state_error = None;
    }

    let resolved_interface = match config.selected_interface.as_deref() {
        Some(name) if !name.trim().is_empty() && !name.trim().eq_ignore_ascii_case("auto") => {
            resolve_interface_ipv4(name)?
        }
        _ => None,
    };
    let bind_ip = resolved_interface.as_ref().map(|(_, ip)| *ip);
    let active_bind_interface = resolved_interface.as_ref().map(|(name, _)| name.clone());
    let active_bind_ip = bind_ip.map(|ip| ip.to_string());
    let audio_bind_addr = (bind_ip.unwrap_or(Ipv4Addr::UNSPECIFIED), config.port);

    let discovery_port = config
        .port
        .checked_add(DISCOVERY_PORT_OFFSET)
        .ok_or_else(|| String::from("Port cannot reserve discovery channel."))?;
    let receiver_probe = UdpSocket::bind(audio_bind_addr)
        .map_err(|error| {
            format!(
                "Cannot listen on UDP {}:{}: {error}",
                audio_bind_addr.0, audio_bind_addr.1
            )
        })?;
    let discovery_probe = UdpSocket::bind((Ipv4Addr::UNSPECIFIED, discovery_port))
        .map_err(|error| format!("Cannot open discovery UDP {discovery_port}: {error}"))?;
    let reply_probe = if let Some(ip) = bind_ip {
        Some(UdpSocket::bind((ip, 0)).map_err(|error| {
            format!("Cannot bind discovery reply socket on {ip}: {error}")
        })?)
    } else {
        None
    };
    drop(receiver_probe);
    drop(discovery_probe);
    drop(reply_probe);

    let stop = Arc::new(AtomicBool::new(false));
    let metrics = Arc::new(RuntimeMetrics::default());
    let (packet_tx, packet_rx) = mpsc::sync_channel::<IncomingPacket>(128);

    let worker_stop = Arc::clone(&stop);
    let worker_metrics = Arc::clone(&metrics);
    let worker_config = config.clone();
    let worker_muted = Arc::clone(&state.muted);
    let worker_gain = Arc::clone(&state.gain_percent);
    let worker = thread::spawn(move || {
        if let Err(error) = run_audio_consumer(
            worker_stop,
            worker_metrics.clone(),
            worker_config,
            packet_rx,
            worker_muted,
            worker_gain,
        ) {
            set_last_error(&worker_metrics, error);
        }
    });

    let udp_stop = Arc::clone(&stop);
    let udp_metrics = Arc::clone(&metrics);
    let udp_tx = packet_tx;
    let udp_worker = thread::spawn(move || {
        if let Err(error) = run_udp_receiver(udp_stop, audio_bind_addr, udp_tx) {
            set_last_error(&udp_metrics, error);
        }
    });

    let discovery_stop = Arc::clone(&stop);
    let discovery_metrics = Arc::clone(&metrics);
    let discovery_muted = Arc::clone(&state.muted);
    let discovery_config = DiscoveryConfig {
        port: config.port,
        secure_mode: config.secure_mode,
        pair_code: config.pair_code.clone(),
        host_id: config.host_id.clone(),
        host_name: config.host_name.clone(),
        bind_ip,
    };
    let discovery_worker = thread::spawn(move || {
        if let Err(error) = run_discovery_responder(
            discovery_stop,
            discovery_config,
            discovery_muted,
            discovery_metrics.clone(),
        ) {
            set_last_error(&discovery_metrics, error);
        }
    });

    {
        let mut guard = state
            .runtime
            .lock()
            .map_err(|_| String::from("Receiver state lock poisoned."))?;
        *guard = Some(AudioRuntime {
            stop,
            worker,
            udp_worker,
            discovery_worker,
            metrics,
            active_bind_ip,
            active_bind_interface,
        });
    }

    refresh_tray_menu(state);
    Ok(())
}

fn stop_receiver_internal(state: &AppState) -> Result<(), String> {
    let runtime = {
        let mut guard = state
            .runtime
            .lock()
            .map_err(|_| String::from("Receiver state lock poisoned."))?;
        guard.take()
    };

    if let Ok(mut state_error) = state.last_error.lock() {
        *state_error = None;
    }

    if let Some(runtime) = runtime {
        runtime.stop.store(true, Ordering::Relaxed);
        let _ = runtime.worker.join();
        let _ = runtime.udp_worker.join();
        let _ = runtime.discovery_worker.join();
    }

    refresh_tray_menu(state);
    Ok(())
}

#[tauri::command]
fn start_receiver(
    port: u16,
    device_name: Option<String>,
    selected_interface: Option<String>,
    secure_mode: bool,
    pair_code: Option<String>,
    receiver_tuning: Option<ReceiverTuning>,
    state: tauri::State<AppState>,
) -> Result<(), String> {
    let tuning = receiver_tuning.unwrap_or_default();
    let host_id = state
        .settings
        .lock()
        .map_err(|_| String::from("Settings lock poisoned."))?
        .host_id
        .clone();
    let normalized_interface = selected_interface.and_then(|value| {
        let trimmed = value.trim();
        if trimmed.is_empty() || trimmed.eq_ignore_ascii_case("auto") {
            None
        } else {
            Some(trimmed.to_string())
        }
    });
    let config = ReceiverConfig {
        port,
        device_name,
        selected_interface: normalized_interface,
        host_id,
        host_name: resolve_host_name(),
        secure_mode,
        pair_code,
        jitter_startup_packets: tuning.jitter_startup_packets,
        jitter_max_pending_packets: tuning.jitter_max_pending_packets,
        max_buffer_samples: tuning.max_buffer_samples,
    };
    start_receiver_internal(&state, config)
}

#[tauri::command]
fn stop_receiver(state: tauri::State<AppState>) -> Result<(), String> {
    stop_receiver_internal(&state)
}

#[tauri::command]
fn receiver_status(state: tauri::State<AppState>) -> Result<ReceiverStatus, String> {
    let muted = state.muted.load(Ordering::Relaxed);
    let gain_percent = state.gain_percent.load(Ordering::Relaxed);
    let guard = state
        .runtime
        .lock()
        .map_err(|_| String::from("Receiver state lock poisoned."))?;

    if let Some(runtime) = guard.as_ref() {
        let alive = !runtime.worker.is_finished() && !runtime.discovery_worker.is_finished();
        if !alive {
            runtime.stop.store(true, Ordering::Relaxed);
        }
        let last_error = runtime
            .metrics
            .last_error
            .lock()
            .ok()
            .and_then(|value| value.clone());
        let connected_phone = runtime
            .metrics
            .connected_client
            .lock()
            .ok()
            .and_then(|value| value.clone())
            .map(|client| {
                let elapsed = client.last_packet_at.elapsed();
                ConnectedPhone {
                    connected: alive && elapsed <= CONNECTED_TIMEOUT,
                    ip: client.ip,
                    source_port: client.source_port,
                    device_name: client.device_name,
                    session_id: client.session_id.to_string(),
                    sample_rate: client.sample_rate,
                    channels: client.channels,
                    encrypted: client.encrypted,
                    codec: String::from(client.codec),
                    last_seen_ms: elapsed.as_millis() as u64,
                }
            });
        let audio_level = if alive && !muted {
            runtime.metrics.audio_level_milli.load(Ordering::Relaxed) as f32 / 1000.0
        } else {
            0.0
        };
        let latency_ms = if alive
            && runtime.metrics.has_rtt.load(Ordering::Relaxed)
            && connected_phone.as_ref().is_some_and(|p| p.connected)
        {
            Some(runtime.metrics.last_rtt_ms.load(Ordering::Relaxed))
        } else {
            None
        };
        Ok(ReceiverStatus {
            running: alive,
            muted,
            gain_percent,
            audio_level,
            output_sample_rate: runtime.metrics.output_sample_rate.load(Ordering::Relaxed),
            output_channels: runtime.metrics.output_channels.load(Ordering::Relaxed),
            latency_ms,
            packets_received: runtime.metrics.packets_received.load(Ordering::Relaxed),
            packets_dropped: runtime.metrics.packets_dropped.load(Ordering::Relaxed),
            dropped_samples: runtime.metrics.dropped_samples.load(Ordering::Relaxed),
            decrypt_failures: runtime.metrics.decrypt_failures.load(Ordering::Relaxed),
            parse_errors: runtime.metrics.parse_errors.load(Ordering::Relaxed),
            discovery_requests: runtime.metrics.discovery_requests.load(Ordering::Relaxed),
            active_bind_ip: if alive {
                runtime.active_bind_ip.clone()
            } else {
                None
            },
            active_bind_interface: if alive {
                runtime.active_bind_interface.clone()
            } else {
                None
            },
            connected_phone,
            last_error,
        })
    } else {
        let last_error = state
            .last_error
            .lock()
            .ok()
            .and_then(|value| value.clone());
        Ok(ReceiverStatus {
            running: false,
            muted,
            gain_percent,
            audio_level: 0.0,
            output_sample_rate: 0,
            output_channels: 0,
            latency_ms: None,
            packets_received: 0,
            packets_dropped: 0,
            dropped_samples: 0,
            decrypt_failures: 0,
            parse_errors: 0,
            discovery_requests: 0,
            active_bind_ip: None,
            active_bind_interface: None,
            connected_phone: None,
            last_error,
        })
    }
}

#[tauri::command]
async fn check_firewall_status(port: u16) -> Result<FirewallStatus, String> {
    if port == 0 || port == u16::MAX {
        return Err(String::from("Port must be between 1 and 65534."));
    }
    tauri::async_runtime::spawn_blocking(move || check_firewall_status_sync(port))
        .await
        .map_err(|error| format!("Firewall check task failed: {error}"))?
}

#[tauri::command]
async fn configure_windows_firewall(port: u16) -> Result<FirewallStatus, String> {
    if port == 0 || port == u16::MAX {
        return Err(String::from("Port must be between 1 and 65534."));
    }
    tauri::async_runtime::spawn_blocking(move || configure_windows_firewall_sync(port))
        .await
        .map_err(|error| format!("Firewall configuration task failed: {error}"))?
}

fn build_firewall_fix_command(audio_port: u16, discovery_port: u16) -> String {
    format!(
        "New-NetFirewallRule -DisplayName \"micOwireless UDP Audio ({audio_port})\" -Direction Inbound -Action Allow -Protocol UDP -LocalPort {audio_port} -Profile Private,Domain,Public; New-NetFirewallRule -DisplayName \"micOwireless UDP Discovery ({discovery_port})\" -Direction Inbound -Action Allow -Protocol UDP -LocalPort {discovery_port} -Profile Private,Domain,Public"
    )
}

fn classify_firewall_status(
    network_category: &str,
    firewall_enabled: bool,
    has_allow_rule: bool,
    has_block_rule: bool,
    audio_port: u16,
    discovery_port: u16,
) -> FirewallStatus {
    let fix_command = build_firewall_fix_command(audio_port, discovery_port);
    let is_public = network_category.eq_ignore_ascii_case("Public");

    let (status, reason_code, summary) = if has_block_rule {
        (
            "blocked",
            "blocked_rule",
            format!(
                "An explicit Windows Firewall Block rule is blocking micOwireless Desktop. Click 'Allow in Firewall (Admin)' to replace it and open UDP {audio_port}/{discovery_port}."
            ),
        )
    } else if !firewall_enabled {
        (
            "ok",
            "firewall_disabled",
            format!(
                "Windows Firewall is disabled on the {network_category} profile. UDP {audio_port}/{discovery_port} are not blocked by Windows Firewall."
            ),
        )
    } else if has_allow_rule && is_public {
        (
            "ok",
            "allowed_public",
            format!(
                "Windows Firewall allows inbound UDP {audio_port}/{discovery_port} on the Public profile (compatible with USB Tethering, Wi-Fi Hotspot, and public networks)."
            ),
        )
    } else if has_allow_rule {
        (
            "ok",
            "allowed_private",
            format!(
                "Windows Firewall allows inbound traffic for micOwireless on UDP {audio_port}/{discovery_port} ({network_category} network)."
            ),
        )
    } else {
        (
            "warning",
            "missing_rule",
            format!(
                "No inbound allow rule was found for UDP {audio_port}/{discovery_port} or this executable. If your phone cannot discover or stream, click 'Allow in Firewall (Admin)'."
            ),
        )
    };

    FirewallStatus {
        status: String::from(status),
        reason_code: String::from(reason_code),
        network_category: String::from(network_category),
        firewall_enabled,
        has_allow_rule,
        has_block_rule,
        audio_port,
        discovery_port,
        summary,
        fix_command,
    }
}

#[cfg(target_os = "windows")]
fn run_powershell_with_timeout(
    args: &[&str],
    timeout: Duration,
) -> Result<std::process::Output, String> {
    use std::io::Read;
    use std::os::windows::process::CommandExt;
    use std::process::{Command, Stdio};

    const CREATE_NO_WINDOW: u32 = 0x0800_0000;
    let mut child = Command::new("powershell")
        .args(args)
        .stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::piped())
        .creation_flags(CREATE_NO_WINDOW)
        .spawn()
        .map_err(|error| format!("Could not launch PowerShell: {error}"))?;

    let mut stdout_pipe = child.stdout.take();
    let mut stderr_pipe = child.stderr.take();
    let stdout_thread = thread::spawn(move || {
        let mut buf = Vec::new();
        if let Some(ref mut pipe) = stdout_pipe {
            let _ = pipe.read_to_end(&mut buf);
        }
        buf
    });
    let stderr_thread = thread::spawn(move || {
        let mut buf = Vec::new();
        if let Some(ref mut pipe) = stderr_pipe {
            let _ = pipe.read_to_end(&mut buf);
        }
        buf
    });

    let deadline = Instant::now() + timeout;
    let status = loop {
        match child.try_wait() {
            Ok(Some(status)) => break status,
            Ok(None) => {
                if Instant::now() >= deadline {
                    let _ = child.kill();
                    let _ = child.wait();
                    let _ = stdout_thread.join();
                    let _ = stderr_thread.join();
                    return Err(String::from("Windows Firewall operation timed out."));
                }
                thread::sleep(Duration::from_millis(50));
            }
            Err(error) => {
                let _ = child.kill();
                let _ = child.wait();
                let _ = stdout_thread.join();
                let _ = stderr_thread.join();
                return Err(format!("Failed while waiting for PowerShell: {error}"));
            }
        }
    };

    let stdout = stdout_thread.join().unwrap_or_default();
    let stderr = stderr_thread.join().unwrap_or_default();
    Ok(std::process::Output {
        status,
        stdout,
        stderr,
    })
}

#[cfg(target_os = "windows")]
fn check_firewall_status_sync(port: u16) -> Result<FirewallStatus, String> {
    let discovery_port = port
        .checked_add(DISCOVERY_PORT_OFFSET)
        .ok_or_else(|| String::from("Port cannot reserve discovery channel."))?;
    let exe_path = std::env::current_exe()
        .ok()
        .map(|path| path.to_string_lossy().into_owned())
        .unwrap_or_default()
        .replace('\'', "''");

    let script = format!(
        r#"
$ErrorActionPreference = 'SilentlyContinue'
function Test-PortMatch([string]$ports, [int]$target, [bool]$allowWildcard) {{
  if ([string]::IsNullOrWhiteSpace($ports) -or $ports.Trim() -eq '*') {{ return $allowWildcard }}
  foreach ($part in $ports.Split(',')) {{
    $s = $part.Trim()
    if ($s -eq '*') {{ if ($allowWildcard) {{ return $true }} else {{ continue }} }}
    if ($s -match '^(\d+)-(\d+)$') {{
      if ($target -ge [int]$Matches[1] -and $target -le [int]$Matches[2]) {{ return $true }}
    }} elseif ($s -match '^\d+$' -and [int]$s -eq $target) {{
      return $true
    }}
  }}
  return $false
}}
$port = {port}
$dPort = {discovery_port}
$exe = '{exe_path}'
$fw = New-Object -ComObject HNetCfg.FwPolicy2
$profMask = [int]$fw.CurrentProfileTypes
$enabledMask = 0
foreach ($bit in @(1, 2, 4)) {{
  if ((($profMask -band $bit) -ne 0) -and [bool]$fw.FirewallEnabled($bit)) {{
    $enabledMask = $enabledMask -bor $bit
  }}
}}
$fwEnabled = ($enabledMask -ne 0)
if (($profMask -band 1) -ne 0) {{ $netCat = 'DomainAuthenticated' }}
elseif (($profMask -band 2) -ne 0) {{ $netCat = 'Private' }}
elseif (($profMask -band 4) -ne 0) {{ $netCat = 'Public' }}
else {{ $netCat = 'Unknown' }}
$requiredMask = if ($enabledMask -ne 0) {{ $enabledMask }} elseif (($profMask -band 7) -ne 0) {{ $profMask -band 7 }} else {{ 2 }}
$allowAudio = $false
$allowDisc = $false
$appAllow = $false
$appBlock = $false
foreach ($r in $fw.Rules) {{
  if (-not $r.Enabled) {{ continue }}
  if ([int]$r.Direction -ne 1) {{ continue }}
  $proto = [int]$r.Protocol
  if ($proto -ne 17 -and $proto -ne 256) {{ continue }}
  $rProf = [int]$r.Profiles
  $app = if ($r.ApplicationName) {{ [Environment]::ExpandEnvironmentVariables($r.ApplicationName) }} else {{ '' }}
  if ($app) {{
    if ($exe -and ($app -ieq $exe)) {{
      if ([int]$r.Action -eq 0 -and (($rProf -band $requiredMask) -ne 0)) {{
        $appBlock = $true
      }} elseif ([int]$r.Action -eq 1 -and (($rProf -band $requiredMask) -eq $requiredMask)) {{
        if ([string]::IsNullOrWhiteSpace($r.LocalPorts) -or $r.LocalPorts.Trim() -eq '*') {{
          $appAllow = $true
        }} else {{
          if (Test-PortMatch $r.LocalPorts $port $true) {{ $allowAudio = $true }}
          if (Test-PortMatch $r.LocalPorts $dPort $true) {{ $allowDisc = $true }}
        }}
      }}
    }}
  }} elseif ([int]$r.Action -eq 1 -and (($rProf -band $requiredMask) -eq $requiredMask)) {{
    if (Test-PortMatch $r.LocalPorts $port $false) {{ $allowAudio = $true }}
    if (Test-PortMatch $r.LocalPorts $dPort $false) {{ $allowDisc = $true }}
  }}
}}
[pscustomobject]@{{
  networkCategory = $netCat
  firewallEnabled = $fwEnabled
  hasAllowRule = ($allowAudio -and $allowDisc) -or $appAllow
  hasBlockRule = $appBlock
}} | ConvertTo-Json -Compress
"#
    );

    let output = run_powershell_with_timeout(
        &["-NoProfile", "-NonInteractive", "-Command", &script],
        Duration::from_secs(15),
    )
    .map_err(|error| format!("Could not query Windows Firewall: {error}"))?;

    if !output.status.success() {
        let stderr = String::from_utf8_lossy(&output.stderr);
        return Err(format!("Windows Firewall check failed: {stderr}"));
    }

    let stdout = String::from_utf8_lossy(&output.stdout);
    let parsed: serde_json::Value = serde_json::from_str(stdout.trim())
        .map_err(|error| format!("Could not parse firewall status: {error}"))?;

    let network_category = parsed["networkCategory"].as_str().unwrap_or("Unknown");
    let firewall_enabled = parsed["firewallEnabled"].as_bool().unwrap_or(true);
    let has_allow_rule = parsed["hasAllowRule"].as_bool().unwrap_or(false);
    let has_block_rule = parsed["hasBlockRule"].as_bool().unwrap_or(false);

    Ok(classify_firewall_status(
        network_category,
        firewall_enabled,
        has_allow_rule,
        has_block_rule,
        port,
        discovery_port,
    ))
}

#[cfg(not(target_os = "windows"))]
fn check_firewall_status_sync(port: u16) -> Result<FirewallStatus, String> {
    let discovery_port = port
        .checked_add(DISCOVERY_PORT_OFFSET)
        .ok_or_else(|| String::from("Port cannot reserve discovery channel."))?;
    Ok(FirewallStatus {
        status: String::from("unknown"),
        reason_code: String::from("unsupported_os"),
        network_category: String::from("Unknown"),
        firewall_enabled: false,
        has_allow_rule: false,
        has_block_rule: false,
        audio_port: port,
        discovery_port,
        summary: String::from("Automatic firewall inspection is only supported on Windows."),
        fix_command: build_firewall_fix_command(port, discovery_port),
    })
}

#[cfg(target_os = "windows")]
fn configure_windows_firewall_sync(port: u16) -> Result<FirewallStatus, String> {
    let discovery_port = port
        .checked_add(DISCOVERY_PORT_OFFSET)
        .ok_or_else(|| String::from("Port cannot reserve discovery channel."))?;
    let exe_path = std::env::current_exe()
        .ok()
        .map(|path| path.to_string_lossy().into_owned())
        .unwrap_or_default()
        .replace('\'', "''");

    let script_path = std::env::temp_dir().join(format!(
        "micowireless-fw-{}-{}.ps1",
        std::process::id(),
        port
    ));
    let script_body = format!(
        r#"$ErrorActionPreference = 'Stop'
$audioRule = 'micOwireless UDP Audio ({port})'
$discRule = 'micOwireless UDP Discovery ({discovery_port})'
$exe = '{exe_path}'
$fw = New-Object -ComObject HNetCfg.FwPolicy2
$toRemove = @()
foreach ($r in $fw.Rules) {{
  $name = [string]$r.Name
  if ($name -eq $audioRule -or $name -eq $discRule) {{
    $toRemove += $name
    continue
  }}
  if ($exe -and [int]$r.Direction -eq 1 -and [int]$r.Action -eq 0 -and $r.ApplicationName) {{
    $app = [Environment]::ExpandEnvironmentVariables($r.ApplicationName)
    if ($app -ieq $exe) {{
      $toRemove += $name
    }}
  }}
}}
foreach ($name in $toRemove) {{
  try {{ $fw.Rules.Remove($name) }} catch {{}}
}}
$rAudio = New-Object -ComObject HNetCfg.FwRule
$rAudio.Name = $audioRule
$rAudio.Direction = 1
$rAudio.Action = 1
$rAudio.Protocol = 17
$rAudio.LocalPorts = '{port}'
$rAudio.Profiles = 7
$rAudio.Enabled = $true
$fw.Rules.Add($rAudio)

$rDisc = New-Object -ComObject HNetCfg.FwRule
$rDisc.Name = $discRule
$rDisc.Direction = 1
$rDisc.Action = 1
$rDisc.Protocol = 17
$rDisc.LocalPorts = '{discovery_port}'
$rDisc.Profiles = 7
$rDisc.Enabled = $true
$fw.Rules.Add($rDisc)
"#
    );
    std::fs::write(&script_path, script_body)
        .map_err(|error| format!("Could not prepare firewall script: {error}"))?;

    let escaped_script = script_path.to_string_lossy().replace('\'', "''");
    let launch_cmd = format!(
        "$p = Start-Process -FilePath 'powershell' -Verb RunAs -Wait -PassThru -WindowStyle Hidden -ArgumentList @('-NoProfile','-ExecutionPolicy','Bypass','-File','{escaped_script}'); exit $p.ExitCode"
    );
    let run_result = run_powershell_with_timeout(
        &["-NoProfile", "-NonInteractive", "-Command", &launch_cmd],
        Duration::from_secs(90),
    );
    let _ = std::fs::remove_file(&script_path);

    let output = run_result
        .map_err(|error| format!("Could not launch elevated firewall setup: {error}"))?;
    if !output.status.success() {
        let stderr = String::from_utf8_lossy(&output.stderr);
        return Err(format!("Firewall update was canceled or failed: {stderr}"));
    }

    check_firewall_status_sync(port)
}

#[cfg(not(target_os = "windows"))]
fn configure_windows_firewall_sync(_port: u16) -> Result<FirewallStatus, String> {
    Err(String::from("Automatic firewall configuration is only supported on Windows."))
}

fn run_udp_receiver(
    stop: Arc<AtomicBool>,
    bind_addr: (Ipv4Addr, u16),
    tx: SyncSender<IncomingPacket>,
) -> Result<(), String> {
    let socket = UdpSocket::bind(bind_addr).map_err(|error| {
        format!(
            "Cannot listen on UDP {}:{}: {error}",
            bind_addr.0, bind_addr.1
        )
    })?;
    socket
        .set_read_timeout(Some(Duration::from_millis(120)))
        .map_err(|error| format!("Failed to set socket timeout: {error}"))?;

    let mut packet_buffer = vec![0_u8; UDP_PACKET_SIZE];
    while !stop.load(Ordering::Relaxed) {
        match socket.recv_from(&mut packet_buffer) {
            Ok((size, source)) => {
                let _ = tx.try_send(IncomingPacket {
                    raw: packet_buffer[..size].to_vec(),
                    source_ip: source.ip().to_string(),
                    source_port: source.port(),
                });
            }
            Err(error)
                if error.kind() == std::io::ErrorKind::WouldBlock
                    || error.kind() == std::io::ErrorKind::TimedOut => {}
            Err(error) => {
                return Err(format!("UDP receive error: {error}"));
            }
        }
    }
    Ok(())
}

fn run_audio_consumer(
    stop: Arc<AtomicBool>,
    metrics: Arc<RuntimeMetrics>,
    config: ReceiverConfig,
    packet_rx: Receiver<IncomingPacket>,
    muted: Arc<AtomicBool>,
    gain_percent: Arc<AtomicU32>,
) -> Result<(), String> {
    let host = cpal::default_host();
    let device = select_output_device(&host, config.device_name.as_deref())?;
    let default_config = device
        .default_output_config()
        .map_err(|error| format!("Could not get output config: {error}"))?;
    let output_sample_rate = default_config.sample_rate().0;
    let output_channels = default_config.channels().max(1) as usize;
    metrics
        .output_sample_rate
        .store(output_sample_rate, Ordering::Relaxed);
    metrics
        .output_channels
        .store(output_channels as u16, Ordering::Relaxed);

    let max_queue_len = (((config.max_buffer_samples as u64 * u64::from(output_sample_rate))
        / u64::from(RECEIVER_SAMPLE_RATE))
    .max(480) as usize)
        * output_channels;
    let queue = Arc::new(Mutex::new(VecDeque::<f32>::with_capacity(max_queue_len)));
    let stream = build_output_stream(
        &device,
        default_config,
        Arc::clone(&queue),
        Arc::clone(&metrics),
        muted,
        gain_percent,
    )?;
    stream
        .play()
        .map_err(|error| format!("Failed to start playback stream: {error}"))?;

    let pairing_key = if config.secure_mode {
        let code = config
            .pair_code
            .as_deref()
            .ok_or_else(|| String::from("Secure mode started without pair code."))?;
        Some(derive_pairing_key(code.trim()))
    } else {
        None
    };

    let mut jitter = JitterBuffer::new(
        config.jitter_startup_packets,
        config.jitter_max_pending_packets,
    );
    let mut resampler = ResamplerState::default();
    let mut ordered_input = VecDeque::<f32>::new();
    let mut opus_decoder: Option<OpusDecoder> = None;
    let mut opus_scratch = vec![0.0_f32; OPUS_MAX_FRAME_SIZE * 2];
    let mut current_session: Option<u64> = None;
    let mut current_format: Option<(u32, u16, u16)> = None;

    while !stop.load(Ordering::Relaxed) {
        match packet_rx.recv_timeout(Duration::from_millis(100)) {
            Ok(incoming) => {
                let parse_result = parse_stream_packet(
                    &incoming.raw,
                    config.secure_mode,
                    pairing_key.as_ref(),
                );

                match parse_result {
                    Ok(packet) => {
                        metrics.packets_received.fetch_add(1, Ordering::Relaxed);
                        let codec_label = if packet.payload_format == PROTOCOL_PAYLOAD_OPUS {
                            "opus"
                        } else {
                            "pcm16"
                        };
                        let source_ip = incoming.source_ip;
                        let device_name = metrics
                            .known_device_names
                            .lock()
                            .ok()
                            .and_then(|names| names.get(&source_ip).cloned());
                        if let Ok(mut client) = metrics.connected_client.lock() {
                            let merged_name = device_name.or_else(|| {
                                client
                                    .as_ref()
                                    .filter(|existing| existing.ip == source_ip)
                                    .and_then(|existing| existing.device_name.clone())
                            });
                            *client = Some(ConnectedClientState {
                                ip: source_ip,
                                source_port: incoming.source_port,
                                device_name: merged_name,
                                session_id: packet.session_id,
                                sample_rate: packet.sample_rate,
                                channels: packet.channels,
                                encrypted: packet.encrypted,
                                codec: codec_label,
                                last_packet_at: Instant::now(),
                            });
                        }
                        if packet.channels == 0 || packet.channels > 2 || packet.sample_rate == 0 {
                            metrics.parse_errors.fetch_add(1, Ordering::Relaxed);
                            set_last_error(
                                &metrics,
                                String::from("Invalid stream packet audio format."),
                            );
                            continue;
                        }

                        let fmt = (packet.sample_rate, packet.channels, packet.payload_format);
                        if current_session != Some(packet.session_id) || current_format != Some(fmt)
                        {
                            current_session = Some(packet.session_id);
                            current_format = Some(fmt);
                            jitter.reset();
                            resampler.reset();
                            ordered_input.clear();
                            metrics.has_rtt.store(false, Ordering::Relaxed);
                            metrics.last_rtt_ms.store(0, Ordering::Relaxed);
                            opus_decoder = if packet.payload_format == PROTOCOL_PAYLOAD_OPUS {
                                OpusDecoder::new(
                                    packet.sample_rate as i32,
                                    usize::from(packet.channels),
                                )
                                .ok()
                            } else {
                                None
                            };
                            if let Ok(mut output) = queue.lock() {
                                output.clear();
                            }
                        }

                        let in_channels = usize::from(packet.channels);
                        let is_opus = packet.payload_format == PROTOCOL_PAYLOAD_OPUS;
                        jitter.push_frame(
                            packet.sequence,
                            packet.frame,
                            in_channels,
                            &mut ordered_input,
                            &metrics,
                            |maybe_frame, missing_frames| match maybe_frame {
                                Some(AudioFrame::Pcm16(samples)) => samples,
                                Some(AudioFrame::Opus(bytes)) => {
                                    if let Some(decoder) = opus_decoder.as_mut() {
                                        let needed = OPUS_MAX_FRAME_SIZE * in_channels;
                                        if opus_scratch.len() < needed {
                                            opus_scratch.resize(needed, 0.0);
                                        }
                                        match decoder.decode(
                                            &bytes,
                                            OPUS_MAX_FRAME_SIZE,
                                            &mut opus_scratch[..needed],
                                        ) {
                                            Ok(decoded_frames) => {
                                                opus_scratch[..decoded_frames * in_channels]
                                                    .to_vec()
                                            }
                                            Err(_) => {
                                                metrics
                                                    .parse_errors
                                                    .fetch_add(1, Ordering::Relaxed);
                                                Vec::new()
                                            }
                                        }
                                    } else {
                                        Vec::new()
                                    }
                                }
                                None => {
                                    let clamped = missing_frames.clamp(120, OPUS_MAX_FRAME_SIZE);
                                    if is_opus {
                                        if let Some(decoder) = opus_decoder.as_mut() {
                                            let needed = clamped * in_channels;
                                            if opus_scratch.len() < needed {
                                                opus_scratch.resize(needed, 0.0);
                                            }
                                            if let Ok(decoded_frames) = decoder.decode(
                                                &[],
                                                clamped,
                                                &mut opus_scratch[..needed],
                                            ) {
                                                return opus_scratch[..decoded_frames * in_channels]
                                                    .to_vec();
                                            }
                                        }
                                    }
                                    vec![0.0; clamped * in_channels]
                                }
                            },
                        );

                        if !ordered_input.is_empty() {
                            let aligned_len = (ordered_input.len() / in_channels) * in_channels;
                            if aligned_len > 0 {
                                let raw: Vec<f32> = ordered_input.drain(..aligned_len).collect();
                                let converted = resampler.process(
                                    &raw,
                                    in_channels,
                                    packet.sample_rate,
                                    output_channels,
                                    output_sample_rate,
                                );
                                if let Ok(mut output) = queue.lock() {
                                    output.extend(converted);
                                    if output.len() > max_queue_len {
                                        let overflow = output.len() - max_queue_len;
                                        let aligned_overflow =
                                            overflow.div_ceil(output_channels) * output_channels;
                                        let to_drop = aligned_overflow.min(output.len());
                                        for _ in 0..to_drop {
                                            output.pop_front();
                                        }
                                        metrics
                                            .dropped_samples
                                            .fetch_add(to_drop, Ordering::Relaxed);
                                    }
                                }
                            }
                        }
                    }
                    Err(PacketError::Decrypt(error)) => {
                        metrics.decrypt_failures.fetch_add(1, Ordering::Relaxed);
                        set_last_error(&metrics, error);
                    }
                    Err(PacketError::Parse(error)) => {
                        metrics.parse_errors.fetch_add(1, Ordering::Relaxed);
                        set_last_error(&metrics, error);
                    }
                }
            }
            Err(mpsc::RecvTimeoutError::Timeout) => {}
            Err(mpsc::RecvTimeoutError::Disconnected) => break,
        }
    }

    metrics.audio_level_milli.store(0, Ordering::Relaxed);
    metrics.has_rtt.store(false, Ordering::Relaxed);
    metrics.last_rtt_ms.store(0, Ordering::Relaxed);
    Ok(())
}

fn record_device_name(metrics: &RuntimeMetrics, source_ip: String, raw_name: Option<&str>) {
    let Some(raw) = raw_name else {
        return;
    };
    let clean_name: String = raw.trim().chars().take(64).collect();
    if clean_name.is_empty() {
        return;
    }
    if let Ok(mut names) = metrics.known_device_names.lock() {
        names.insert(source_ip.clone(), clean_name.clone());
    }
    if let Ok(mut client) = metrics.connected_client.lock() {
        if let Some(existing) = client.as_mut() {
            if existing.ip == source_ip {
                existing.device_name = Some(clean_name);
            }
        }
    }
}

fn run_discovery_responder(
    stop: Arc<AtomicBool>,
    config: DiscoveryConfig,
    muted: Arc<AtomicBool>,
    metrics: Arc<RuntimeMetrics>,
) -> Result<(), String> {
    run_discovery_responder_with_ready(stop, config, muted, metrics, None)
}

fn run_discovery_responder_with_ready(
    stop: Arc<AtomicBool>,
    config: DiscoveryConfig,
    muted: Arc<AtomicBool>,
    metrics: Arc<RuntimeMetrics>,
    ready: Option<mpsc::Sender<Result<(), String>>>,
) -> Result<(), String> {
    let signal_err = |error: String| -> Result<(), String> {
        if let Some(ref tx) = ready {
            let _ = tx.send(Err(error.clone()));
        }
        Err(error)
    };

    let discovery_port = match config.port.checked_add(DISCOVERY_PORT_OFFSET) {
        Some(port) => port,
        None => return signal_err(String::from("Could not reserve discovery port.")),
    };
    let socket = match UdpSocket::bind((Ipv4Addr::UNSPECIFIED, discovery_port)) {
        Ok(socket) => socket,
        Err(error) => {
            return signal_err(format!("Cannot bind discovery UDP {discovery_port}: {error}"));
        }
    };
    if let Err(error) = socket.set_read_timeout(Some(Duration::from_millis(120))) {
        return signal_err(format!("Cannot configure discovery socket timeout: {error}"));
    }

    let reply_socket = if let Some(selected_ip) = config.bind_ip {
        match UdpSocket::bind((selected_ip, 0)) {
            Ok(rs) => Some(rs),
            Err(error) => {
                return signal_err(format!(
                    "Cannot bind discovery reply socket on {selected_ip}: {error}"
                ));
            }
        }
    } else {
        None
    };

    if let Some(ref tx) = ready {
        let _ = tx.send(Ok(()));
    }

    let send_reply = |payload: &[u8], source: std::net::SocketAddr| {
        if let Some(ref rs) = reply_socket {
            let _ = rs.send_to(payload, source);
        } else {
            let _ = socket.send_to(payload, source);
        }
    };

    let mut buffer = [0_u8; 2048];
    while !stop.load(Ordering::Relaxed) {
        match socket.recv_from(&mut buffer) {
            Ok((size, source)) => {
                let request_bytes = &buffer[..size];
                let request_text = match std::str::from_utf8(request_bytes) {
                    Ok(value) => value,
                    Err(_) => continue,
                };

                let request = match serde_json::from_str::<serde_json::Value>(request_text) {
                    Ok(value) => value,
                    Err(_) => continue,
                };

                let protocol = request["protocol"].as_str().unwrap_or("");
                if protocol != PROTOCOL_NAME {
                    continue;
                }
                let kind = request["kind"].as_str().unwrap_or("");

                match kind {
                    "discover" => {
                        if let Some(target_id) = request["targetHostId"]
                            .as_str()
                            .map(str::trim)
                            .filter(|s| !s.is_empty())
                        {
                            if !target_id.eq_ignore_ascii_case(&config.host_id) {
                                continue;
                            }
                        }

                        metrics.discovery_requests.fetch_add(1, Ordering::Relaxed);
                        record_device_name(
                            &metrics,
                            source.ip().to_string(),
                            request["deviceName"].as_str(),
                        );

                        let proof = request["nonce"]
                            .as_str()
                            .map(str::trim)
                            .filter(|n| (8..=64).contains(&n.len()))
                            .and_then(|nonce| {
                                config
                                    .pair_code
                                    .as_deref()
                                    .map(str::trim)
                                    .filter(|code| code.len() >= 6)
                                    .map(|code| {
                                        compute_discovery_proof(
                                            code,
                                            &config.host_id,
                                            config.port,
                                            nonce,
                                        )
                                    })
                            });

                        let preferred_ip = config.bind_ip.map(|ip| ip.to_string());
                        let ips = match config.bind_ip {
                            Some(ip) => vec![ip.to_string()],
                            None => list_network_interfaces_internal()
                                .into_iter()
                                .map(|i| i.ip)
                                .collect(),
                        };

                        let response = DiscoveryResponse {
                            kind: "discover_response",
                            protocol: PROTOCOL_NAME,
                            host_id: config.host_id.clone(),
                            name: config.host_name.clone(),
                            port: config.port,
                            secure_required: config.secure_mode,
                            preferred_ip,
                            ips,
                            proof,
                        };

                        if let Ok(payload) = serde_json::to_vec(&response) {
                            send_reply(&payload, source);
                        }
                    }
                    "ping" => {
                        let sent_at_ms = request["sentAtMs"].as_u64().unwrap_or(0);
                        if let Some(rtt) = request["lastRttMs"].as_u64() {
                            metrics
                                .last_rtt_ms
                                .store(rtt.min(9999) as u32, Ordering::Relaxed);
                            metrics.has_rtt.store(true, Ordering::Relaxed);
                        }
                        record_device_name(
                            &metrics,
                            source.ip().to_string(),
                            request["deviceName"].as_str(),
                        );

                        let pong = serde_json::json!({
                            "kind": "pong",
                            "protocol": PROTOCOL_NAME,
                            "sentAtMs": sent_at_ms,
                            "running": true,
                            "muted": muted.load(Ordering::Relaxed),
                        });
                        if let Ok(payload) = serde_json::to_vec(&pong) {
                            send_reply(&payload, source);
                        }
                    }
                    _ => {}
                }
            }
            Err(error)
                if error.kind() == std::io::ErrorKind::WouldBlock
                    || error.kind() == std::io::ErrorKind::TimedOut => {}
            Err(error) => {
                return Err(format!("Discovery socket error: {error}"));
            }
        }
    }

    Ok(())
}

fn parse_stream_packet(
    packet: &[u8],
    secure_mode: bool,
    pairing_key: Option<&[u8; 32]>,
) -> Result<StreamPacket, PacketError> {
    if packet.len() < PROTOCOL_HEADER_LEN {
        return Err(PacketError::Parse(String::from(
            "Packet is smaller than protocol header.",
        )));
    }
    if packet[0..4] != PROTOCOL_MAGIC {
        return Err(PacketError::Parse(String::from("Protocol magic mismatch.")));
    }

    let version = packet[4];
    if version != PROTOCOL_VERSION {
        return Err(PacketError::Parse(format!(
            "Unsupported protocol version: {version}",
        )));
    }

    let flags = packet[5];
    let payload_len = u16::from_le_bytes([packet[6], packet[7]]) as usize;
    if packet.len() != PROTOCOL_HEADER_LEN + payload_len {
        return Err(PacketError::Parse(String::from(
            "Payload length does not match packet size.",
        )));
    }

    let sequence = u32::from_le_bytes([packet[8], packet[9], packet[10], packet[11]]);
    let session_id = u64::from_le_bytes([
        packet[12], packet[13], packet[14], packet[15], packet[16], packet[17], packet[18],
        packet[19],
    ]);
    let sample_rate = u32::from_le_bytes([packet[20], packet[21], packet[22], packet[23]]);
    let channels = u16::from_le_bytes([packet[24], packet[25]]);
    let payload_format = u16::from_le_bytes([packet[26], packet[27]]);
    if payload_format != PROTOCOL_PAYLOAD_PCM16 && payload_format != PROTOCOL_PAYLOAD_OPUS {
        return Err(PacketError::Parse(format!(
            "Unsupported payload format {payload_format}.",
        )));
    }

    let encrypted = flags & PROTOCOL_FLAG_ENCRYPTED != 0;
    if secure_mode && !encrypted {
        return Err(PacketError::Parse(String::from(
            "Secure receiver requires encrypted packets.",
        )));
    }

    let header = &packet[..PROTOCOL_HEADER_LEN];
    let payload = &packet[PROTOCOL_HEADER_LEN..];
    let audio_bytes = if encrypted {
        let key = pairing_key.ok_or_else(|| {
            PacketError::Decrypt(String::from(
                "Encrypted packet arrived without pairing key.",
            ))
        })?;
        decrypt_audio_payload(payload, header, session_id, sequence, key)?
    } else {
        payload.to_vec()
    };

    let frame = if payload_format == PROTOCOL_PAYLOAD_OPUS {
        if audio_bytes.is_empty() {
            return Err(PacketError::Parse(String::from("Empty Opus packet.")));
        }
        AudioFrame::Opus(audio_bytes)
    } else {
        if audio_bytes.len() % 2 != 0 {
            return Err(PacketError::Parse(String::from(
                "PCM payload is not aligned to 16-bit samples.",
            )));
        }

        let mut samples = Vec::with_capacity(audio_bytes.len() / 2);
        for chunk in audio_bytes.chunks_exact(2) {
            let value = i16::from_le_bytes([chunk[0], chunk[1]]);
            samples.push(value as f32 / i16::MAX as f32);
        }
        AudioFrame::Pcm16(samples)
    };

    Ok(StreamPacket {
        sequence,
        session_id,
        sample_rate,
        channels,
        encrypted,
        payload_format,
        frame,
    })
}

fn decrypt_audio_payload(
    payload: &[u8],
    header: &[u8],
    session_id: u64,
    sequence: u32,
    key: &[u8; 32],
) -> Result<Vec<u8>, PacketError> {
    let cipher = ChaCha20Poly1305::new_from_slice(key).map_err(|error| {
        PacketError::Decrypt(format!("Could not initialize stream cipher: {error}"))
    })?;
    let nonce_value = build_nonce(session_id, sequence);
    let nonce = Nonce::from_slice(&nonce_value);
    cipher
        .decrypt(
            nonce,
            chacha20poly1305::aead::Payload {
                msg: payload,
                aad: header,
            },
        )
        .map_err(|_| PacketError::Decrypt(String::from("Pair code mismatch or tampered packet.")))
}

fn build_nonce(session_id: u64, sequence: u32) -> [u8; 12] {
    let mut nonce = [0_u8; 12];
    nonce[0..8].copy_from_slice(&session_id.to_le_bytes());
    nonce[8..12].copy_from_slice(&sequence.to_le_bytes());
    nonce
}

fn derive_pairing_key(pair_code: &str) -> [u8; 32] {
    let digest = Sha256::digest(pair_code.as_bytes());
    let mut key = [0_u8; 32];
    key.copy_from_slice(&digest);
    key
}

fn list_local_ipv4_internal() -> Vec<String> {
    let mut addresses = Vec::<String>::new();
    if let Ok(interfaces) = local_ip_address::list_afinet_netifas() {
        for (_, ip) in interfaces {
            if let IpAddr::V4(value) = ip {
                let text = value.to_string();
                if !addresses.contains(&text) {
                    addresses.push(text);
                }
            }
        }
    }
    if !addresses.iter().any(|ip| ip == "127.0.0.1") {
        addresses.push(String::from("127.0.0.1"));
    }
    addresses.sort();
    addresses
}

fn select_output_device(
    host: &cpal::Host,
    preferred: Option<&str>,
) -> Result<cpal::Device, String> {
    if let Some(target_name) = preferred {
        let lowered_target = target_name.to_lowercase();
        let devices = host
            .output_devices()
            .map_err(|error| format!("Could not query output devices: {error}"))?;
        for device in devices {
            if let Ok(name) = device.name() {
                if name.to_lowercase() == lowered_target {
                    return Ok(device);
                }
            }
        }
        return Err(format!("Output device '{target_name}' not found."));
    }

    host.default_output_device()
        .ok_or_else(|| String::from("No default output device available."))
}

fn build_output_stream(
    device: &cpal::Device,
    default_config: cpal::SupportedStreamConfig,
    queue: Arc<Mutex<VecDeque<f32>>>,
    metrics: Arc<RuntimeMetrics>,
    muted: Arc<AtomicBool>,
    gain_percent: Arc<AtomicU32>,
) -> Result<cpal::Stream, String> {
    let sample_format = default_config.sample_format();
    let config: StreamConfig = default_config.into();

    let stream = match sample_format {
        SampleFormat::F32 => {
            let queue_for_callback = Arc::clone(&queue);
            let metrics_for_level = Arc::clone(&metrics);
            let metrics_for_error = Arc::clone(&metrics);
            let muted_cb = Arc::clone(&muted);
            let gain_cb = Arc::clone(&gain_percent);
            device
                .build_output_stream(
                    &config,
                    move |output: &mut [f32], _| {
                        write_f32_output(
                            output,
                            &queue_for_callback,
                            &metrics_for_level,
                            &muted_cb,
                            &gain_cb,
                        );
                    },
                    move |error| {
                        set_last_error(&metrics_for_error, format!("Playback error: {error}"));
                    },
                    None,
                )
                .map_err(|error| format!("Could not create f32 stream: {error}"))?
        }
        SampleFormat::I16 => {
            let queue_for_callback = Arc::clone(&queue);
            let metrics_for_level = Arc::clone(&metrics);
            let metrics_for_error = Arc::clone(&metrics);
            let muted_cb = Arc::clone(&muted);
            let gain_cb = Arc::clone(&gain_percent);
            device
                .build_output_stream(
                    &config,
                    move |output: &mut [i16], _| {
                        write_i16_output(
                            output,
                            &queue_for_callback,
                            &metrics_for_level,
                            &muted_cb,
                            &gain_cb,
                        );
                    },
                    move |error| {
                        set_last_error(&metrics_for_error, format!("Playback error: {error}"));
                    },
                    None,
                )
                .map_err(|error| format!("Could not create i16 stream: {error}"))?
        }
        SampleFormat::U16 => {
            let queue_for_callback = Arc::clone(&queue);
            let metrics_for_level = Arc::clone(&metrics);
            let metrics_for_error = Arc::clone(&metrics);
            let muted_cb = Arc::clone(&muted);
            let gain_cb = Arc::clone(&gain_percent);
            device
                .build_output_stream(
                    &config,
                    move |output: &mut [u16], _| {
                        write_u16_output(
                            output,
                            &queue_for_callback,
                            &metrics_for_level,
                            &muted_cb,
                            &gain_cb,
                        );
                    },
                    move |error| {
                        set_last_error(&metrics_for_error, format!("Playback error: {error}"));
                    },
                    None,
                )
                .map_err(|error| format!("Could not create u16 stream: {error}"))?
        }
        other => {
            return Err(format!("Unsupported output sample format: {other:?}"));
        }
    };

    Ok(stream)
}

fn update_audio_level(metrics: &RuntimeMetrics, sum_sq: f64, peak: f32, count: usize, muted: bool) {
    if muted || count == 0 {
        metrics.audio_level_milli.store(0, Ordering::Relaxed);
        return;
    }
    let rms = (sum_sq / count as f64).sqrt() as f32;
    let level = (rms * 1.8).max(peak * 0.85).clamp(0.0, 1.0);
    metrics
        .audio_level_milli
        .store((level * 1000.0) as u32, Ordering::Relaxed);
}

fn write_f32_output(
    output: &mut [f32],
    queue: &Arc<Mutex<VecDeque<f32>>>,
    metrics: &RuntimeMetrics,
    muted: &AtomicBool,
    gain_percent: &AtomicU32,
) {
    let is_muted = muted.load(Ordering::Relaxed);
    let gain = gain_percent.load(Ordering::Relaxed).min(MAX_GAIN_PERCENT) as f32 / 100.0;
    let mut sum_sq = 0.0_f64;
    let mut peak = 0.0_f32;
    if let Ok(mut samples) = queue.lock() {
        for slot in output.iter_mut() {
            let raw = samples.pop_front().unwrap_or(0.0);
            if is_muted {
                *slot = 0.0;
            } else {
                let scaled = (raw * gain).clamp(-1.0, 1.0);
                *slot = scaled;
                let abs = scaled.abs();
                if abs > peak {
                    peak = abs;
                }
                sum_sq += f64::from(scaled) * f64::from(scaled);
            }
        }
    } else {
        for slot in output.iter_mut() {
            *slot = 0.0;
        }
    }
    update_audio_level(metrics, sum_sq, peak, output.len(), is_muted);
}

fn write_i16_output(
    output: &mut [i16],
    queue: &Arc<Mutex<VecDeque<f32>>>,
    metrics: &RuntimeMetrics,
    muted: &AtomicBool,
    gain_percent: &AtomicU32,
) {
    let is_muted = muted.load(Ordering::Relaxed);
    let gain = gain_percent.load(Ordering::Relaxed).min(MAX_GAIN_PERCENT) as f32 / 100.0;
    let mut sum_sq = 0.0_f64;
    let mut peak = 0.0_f32;
    if let Ok(mut samples) = queue.lock() {
        for slot in output.iter_mut() {
            let raw = samples.pop_front().unwrap_or(0.0);
            if is_muted {
                *slot = 0;
            } else {
                let scaled = (raw * gain).clamp(-1.0, 1.0);
                *slot = (scaled * i16::MAX as f32) as i16;
                let abs = scaled.abs();
                if abs > peak {
                    peak = abs;
                }
                sum_sq += f64::from(scaled) * f64::from(scaled);
            }
        }
    } else {
        for slot in output.iter_mut() {
            *slot = 0;
        }
    }
    update_audio_level(metrics, sum_sq, peak, output.len(), is_muted);
}

fn write_u16_output(
    output: &mut [u16],
    queue: &Arc<Mutex<VecDeque<f32>>>,
    metrics: &RuntimeMetrics,
    muted: &AtomicBool,
    gain_percent: &AtomicU32,
) {
    let is_muted = muted.load(Ordering::Relaxed);
    let gain = gain_percent.load(Ordering::Relaxed).min(MAX_GAIN_PERCENT) as f32 / 100.0;
    let mut sum_sq = 0.0_f64;
    let mut peak = 0.0_f32;
    if let Ok(mut samples) = queue.lock() {
        for slot in output.iter_mut() {
            let raw = samples.pop_front().unwrap_or(0.0);
            if is_muted {
                *slot = u16::MAX / 2;
            } else {
                let scaled = (raw * gain).clamp(-1.0, 1.0);
                *slot = ((scaled + 1.0) * 0.5 * u16::MAX as f32) as u16;
                let abs = scaled.abs();
                if abs > peak {
                    peak = abs;
                }
                sum_sq += f64::from(scaled) * f64::from(scaled);
            }
        }
    } else {
        for slot in output.iter_mut() {
            *slot = u16::MAX / 2;
        }
    }
    update_audio_level(metrics, sum_sq, peak, output.len(), is_muted);
}

fn set_last_error(metrics: &RuntimeMetrics, value: String) {
    if let Ok(mut last_error) = metrics.last_error.lock() {
        *last_error = Some(value);
    }
}

enum SingleInstance {
    Primary(TcpListener),
    AlreadyRunning,
    Unavailable,
}

fn acquire_single_instance() -> SingleInstance {
    match TcpListener::bind(SINGLE_INSTANCE_ADDR) {
        Ok(listener) => SingleInstance::Primary(listener),
        Err(_) => {
            let addr = SINGLE_INSTANCE_ADDR.parse().ok();
            if let Some(addr) = addr {
                if let Ok(mut stream) =
                    TcpStream::connect_timeout(&addr, Duration::from_millis(300))
                {
                    let _ = stream.set_read_timeout(Some(Duration::from_millis(300)));
                    let _ = stream.write_all(b"MICOWIRELESS_SHOW\n");
                    let mut buf = [0_u8; 32];
                    if let Ok(n) = stream.read(&mut buf) {
                        if buf[..n].starts_with(b"MICOWIRELESS_OK") {
                            return SingleInstance::AlreadyRunning;
                        }
                    }
                }
            }
            SingleInstance::Unavailable
        }
    }
}

#[cfg_attr(mobile, tauri::mobile_entry_point)]
pub fn run() {
    let instance_listener = match acquire_single_instance() {
        SingleInstance::Primary(listener) => Some(listener),
        SingleInstance::AlreadyRunning => return,
        SingleInstance::Unavailable => None,
    };

    #[cfg_attr(feature = "ms-store", allow(unused_mut))]
    let mut builder = tauri::Builder::default()
        .manage(AppState::default())
        .plugin(tauri_plugin_opener::init())
        .plugin(tauri_plugin_process::init());
    #[cfg(not(feature = "ms-store"))]
    {
        builder = builder.plugin(tauri_plugin_updater::Builder::new().build());
    }

    builder
        .setup(move |app| {
            if let Some(listener) = instance_listener {
                let handle = app.handle().clone();
                thread::spawn(move || {
                    for stream in listener.incoming().flatten() {
                        let mut stream = stream;
                        let mut buf = [0_u8; 64];
                        let _ = stream.set_read_timeout(Some(Duration::from_millis(200)));
                        let _ = stream.read(&mut buf);
                        let _ = stream.write_all(b"MICOWIRELESS_OK\n");
                        show_main_window(&handle);
                    }
                });
            }

            let state = app.state::<AppState>();
            let system_pt = detect_system_is_pt();
            state.system_is_pt.store(system_pt, Ordering::Relaxed);

            let settings_path = resolve_settings_path(app.handle());
            let loaded_settings = load_settings_from_path(settings_path.as_ref());
            let _ = save_settings_to_path(settings_path.as_ref(), &loaded_settings);
            state
                .gain_percent
                .store(loaded_settings.gain_percent, Ordering::Relaxed);
            if let Ok(mut guard) = state.settings_path.lock() {
                *guard = settings_path;
            }
            let start_minimized = loaded_settings.start_minimized;
            if let Ok(mut guard) = state.settings.lock() {
                *guard = loaded_settings;
            }

            let is_autostart = std::env::args().any(|arg| arg == "--autostart");
            if is_autostart && start_minimized {
                if let Some(window) = app.get_webview_window("main") {
                    let _ = window.hide();
                }
            }

            let open_item = MenuItem::with_id(app, "open", "Open micOwireless", true, None::<&str>)?;
            let toggle_receiver_item = MenuItem::with_id(
                app,
                "toggle_receiver",
                "Start Receiver",
                true,
                None::<&str>,
            )?;
            let toggle_mute_item = MenuItem::with_id(
                app,
                "toggle_mute",
                "Mute Microphone",
                true,
                None::<&str>,
            )?;
            let quit_item = MenuItem::with_id(app, "quit", "Quit", true, None::<&str>)?;

            let menu = MenuBuilder::new(app)
                .item(&open_item)
                .item(&toggle_receiver_item)
                .item(&toggle_mute_item)
                .separator()
                .item(&quit_item)
                .build()?;

            let mut tray_builder = TrayIconBuilder::with_id("main-tray")
                .menu(&menu)
                .tooltip("micOwireless Desktop")
                .show_menu_on_left_click(false)
                .on_menu_event(|app, event| {
                    let state = app.state::<AppState>();
                    match event.id().as_ref() {
                        "open" => show_main_window(app),
                        "toggle_receiver" => {
                            if is_receiver_alive(&state) {
                                let _ = stop_receiver_internal(&state);
                            } else {
                                let config = state
                                    .settings
                                    .lock()
                                    .ok()
                                    .map(|s| s.to_receiver_config());
                                if let Some(cfg) = config {
                                    if let Err(err) = start_receiver_internal(&state, cfg) {
                                        if let Ok(mut last_err) = state.last_error.lock() {
                                            *last_err = Some(err);
                                        }
                                        show_main_window(app);
                                    }
                                }
                            }
                        }
                        "toggle_mute" => {
                            let prev = state.muted.load(Ordering::Relaxed);
                            state.muted.store(!prev, Ordering::Relaxed);
                            refresh_tray_menu(&state);
                        }
                        "quit" => {
                            state.quitting.store(true, Ordering::Relaxed);
                            let _ = stop_receiver_internal(&state);
                            app.exit(0);
                        }
                        _ => {}
                    }
                })
                .on_tray_icon_event(|tray, event| {
                    if let TrayIconEvent::Click {
                        button: MouseButton::Left,
                        button_state: MouseButtonState::Up,
                        ..
                    }
                    | TrayIconEvent::DoubleClick {
                        button: MouseButton::Left,
                        ..
                    } = event
                    {
                        show_main_window(tray.app_handle());
                    }
                });

            if let Some(icon) = app.default_window_icon().cloned() {
                tray_builder = tray_builder.icon(icon);
            }

            let tray = tray_builder.build(app)?;
            if let Ok(mut guard) = state.tray.lock() {
                *guard = Some(TrayHandles {
                    tray,
                    open_item,
                    toggle_receiver_item,
                    toggle_mute_item,
                    quit_item,
                });
            }
            refresh_tray_menu(&state);
            Ok(())
        })
        .on_window_event(|window, event| {
            if let WindowEvent::CloseRequested { api, .. } = event {
                let state = window.state::<AppState>();
                let quitting = state.quitting.load(Ordering::Relaxed);
                let close_to_tray = state
                    .settings
                    .lock()
                    .ok()
                    .map(|s| s.close_to_tray)
                    .unwrap_or(true);
                if !quitting && close_to_tray {
                    api.prevent_close();
                    let _ = window.hide();
                } else {
                    let _ = stop_receiver_internal(&state);
                }
            }
        })
        .invoke_handler(tauri::generate_handler![
            is_portable_mode,
            is_store_build,
            get_host_info,
            list_local_ipv4,
            list_network_interfaces,
            list_output_devices,
            check_virtual_audio,
            install_vb_cable,
            open_windows_sound_settings,
            open_windows_startup_settings,
            load_settings,
            save_settings,
            get_autostart,
            set_autostart,
            set_muted,
            set_gain,
            prepare_for_exit,
            start_receiver,
            stop_receiver,
            receiver_status,
            check_firewall_status,
            configure_windows_firewall
        ])
        .run(tauri::generate_context!())
        .expect("error while running tauri application");
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::net::UdpSocket;

    fn packet_from_i16(
        sequence: u32,
        session_id: u64,
        channels: u16,
        samples: &[i16],
        secure_key: Option<&[u8; 32]>,
    ) -> Vec<u8> {
        let mut payload = Vec::with_capacity(samples.len() * 2);
        for sample in samples {
            payload.extend_from_slice(&sample.to_le_bytes());
        }

        let flags = if secure_key.is_some() {
            PROTOCOL_FLAG_ENCRYPTED
        } else {
            0
        };
        let payload_bytes = if let Some(key) = secure_key {
            let payload_len = payload.len() + 16;
            let mut header = [0_u8; PROTOCOL_HEADER_LEN];
            header[0..4].copy_from_slice(&PROTOCOL_MAGIC);
            header[4] = PROTOCOL_VERSION;
            header[5] = flags;
            header[6..8].copy_from_slice(&(payload_len as u16).to_le_bytes());
            header[8..12].copy_from_slice(&sequence.to_le_bytes());
            header[12..20].copy_from_slice(&session_id.to_le_bytes());
            header[20..24].copy_from_slice(&48_000_u32.to_le_bytes());
            header[24..26].copy_from_slice(&channels.to_le_bytes());
            header[26..28].copy_from_slice(&PROTOCOL_PAYLOAD_PCM16.to_le_bytes());

            let cipher = ChaCha20Poly1305::new_from_slice(key).expect("cipher");
            let nonce = build_nonce(session_id, sequence);
            cipher
                .encrypt(
                    Nonce::from_slice(&nonce),
                    chacha20poly1305::aead::Payload {
                        msg: &payload,
                        aad: &header,
                    },
                )
                .expect("encrypt")
        } else {
            payload
        };

        let mut packet = Vec::with_capacity(PROTOCOL_HEADER_LEN + payload_bytes.len());
        packet.extend_from_slice(&PROTOCOL_MAGIC);
        packet.push(PROTOCOL_VERSION);
        packet.push(flags);
        packet.extend_from_slice(&(payload_bytes.len() as u16).to_le_bytes());
        packet.extend_from_slice(&sequence.to_le_bytes());
        packet.extend_from_slice(&session_id.to_le_bytes());
        packet.extend_from_slice(&48_000_u32.to_le_bytes());
        packet.extend_from_slice(&channels.to_le_bytes());
        packet.extend_from_slice(&PROTOCOL_PAYLOAD_PCM16.to_le_bytes());
        packet.extend_from_slice(&payload_bytes);
        packet
    }

    #[test]
    fn parse_plain_packet() {
        let packet = packet_from_i16(7, 42, 1, &[1000, -1000, 500], None);
        let parsed = parse_stream_packet(&packet, false, None).expect("parse plain");
        assert_eq!(parsed.sequence, 7);
        assert_eq!(parsed.session_id, 42);
        assert_eq!(parsed.sample_rate, 48_000);
        assert_eq!(parsed.channels, 1);
        assert!(!parsed.encrypted);
        assert_eq!(parsed.payload_format, PROTOCOL_PAYLOAD_PCM16);
        let AudioFrame::Pcm16(samples) = parsed.frame else {
            panic!("expected PCM16 frame");
        };
        assert_eq!(samples.len(), 3);
    }

    #[test]
    fn parse_encrypted_packet() {
        let key = derive_pairing_key("ABCDEF12");
        let packet = packet_from_i16(9, 500, 1, &[1234, -800], Some(&key));
        let parsed = parse_stream_packet(&packet, true, Some(&key)).expect("parse encrypted");
        assert_eq!(parsed.sequence, 9);
        assert_eq!(parsed.session_id, 500);
        assert_eq!(parsed.sample_rate, 48_000);
        assert!(parsed.encrypted);
        let AudioFrame::Pcm16(samples) = parsed.frame else {
            panic!("expected PCM16 frame");
        };
        assert_eq!(samples.len(), 2);
    }

    #[test]
    fn jitter_buffer_drops_missing_packets() {
        let metrics = RuntimeMetrics::default();
        let mut jitter = JitterBuffer::new(1, 2);
        let mut output = VecDeque::<f32>::new();

        jitter.push_packet(0, vec![0.1, 0.2], &mut output, &metrics);
        jitter.push_packet(2, vec![0.3, 0.4], &mut output, &metrics);
        jitter.push_packet(3, vec![0.5, 0.6], &mut output, &metrics);
        jitter.push_packet(4, vec![0.7, 0.8], &mut output, &metrics);

        assert!(
            metrics.packets_dropped.load(Ordering::Relaxed) >= 1,
            "Expected at least one dropped packet from missing sequence"
        );
        assert!(
            output.iter().any(|sample| *sample == 0.0),
            "Expected silence insertion for dropped packet"
        );
    }

    #[test]
    fn parse_large_60ms_stereo_packet() {
        let key = derive_pairing_key("ABCDEF12");
        let stereo_samples = vec![512_i16; 5760];
        let packet = packet_from_i16(12, 999, 2, &stereo_samples, Some(&key));
        assert_eq!(packet.len(), 11_564);
        assert!(packet.len() <= UDP_PACKET_SIZE);

        let parsed = parse_stream_packet(&packet, true, Some(&key)).expect("parse 60ms stereo");
        assert_eq!(parsed.sequence, 12);
        assert_eq!(parsed.session_id, 999);
        assert_eq!(parsed.channels, 2);
        let AudioFrame::Pcm16(samples) = parsed.frame else {
            panic!("expected PCM16 frame");
        };
        assert_eq!(samples.len(), 5760);
    }

    #[test]
    fn jitter_buffer_rejects_late_packets() {
        let metrics = RuntimeMetrics::default();
        let mut jitter = JitterBuffer::new(1, 2);
        let mut output = VecDeque::<f32>::new();

        jitter.push_packet(0, vec![0.1, 0.2], &mut output, &metrics);
        jitter.push_packet(2, vec![0.3, 0.4], &mut output, &metrics);
        jitter.push_packet(3, vec![0.5, 0.6], &mut output, &metrics);
        jitter.push_packet(4, vec![0.7, 0.8], &mut output, &metrics);

        let dropped_before_late = metrics.packets_dropped.load(Ordering::Relaxed);
        assert!(dropped_before_late >= 1);
        assert!(jitter.pending.is_empty());

        jitter.push_packet(1, vec![0.9, 1.0], &mut output, &metrics);
        assert!(jitter.pending.is_empty());
        assert_eq!(
            metrics.packets_dropped.load(Ordering::Relaxed),
            dropped_before_late + 1
        );
    }

    #[test]
    fn jitter_buffer_handles_sequence_wraparound() {
        let metrics = RuntimeMetrics::default();
        let mut jitter = JitterBuffer::new(2, 4);
        let mut output = VecDeque::<f32>::new();

        jitter.push_packet(u32::MAX, vec![0.2], &mut output, &metrics);
        jitter.push_packet(0, vec![0.3], &mut output, &metrics);
        jitter.push_packet(1, vec![0.4], &mut output, &metrics);

        assert_eq!(output.iter().copied().collect::<Vec<_>>(), vec![0.2, 0.3, 0.4]);
        assert_eq!(jitter.expected_sequence, Some(2));
        assert!(jitter.pending.is_empty());

        jitter.push_packet(u32::MAX, vec![0.9], &mut output, &metrics);
        assert!(jitter.pending.is_empty());
        assert_eq!(metrics.packets_dropped.load(Ordering::Relaxed), 1);
    }

    fn reserve_discovery_base_port() -> u16 {
        for _ in 0..32 {
            let Ok(audio_probe) = UdpSocket::bind((Ipv4Addr::UNSPECIFIED, 0)) else {
                continue;
            };
            let base_port = match audio_probe.local_addr() {
                Ok(addr) => addr.port(),
                Err(_) => continue,
            };
            if base_port == 0 || base_port >= u16::MAX - 1 {
                continue;
            }
            if UdpSocket::bind((Ipv4Addr::UNSPECIFIED, base_port + DISCOVERY_PORT_OFFSET)).is_ok() {
                return base_port;
            }
        }
        panic!("could not reserve contiguous UDP discovery test ports");
    }

    static DISCOVERY_TEST_LOCK: std::sync::Mutex<()> = std::sync::Mutex::new(());

    fn spawn_discovery_responder_for_test(
        stop: Arc<AtomicBool>,
        muted: Arc<AtomicBool>,
        metrics: Arc<RuntimeMetrics>,
        host_id: String,
        bind_ip: Option<Ipv4Addr>,
    ) -> (u16, thread::JoinHandle<Result<(), String>>) {
        let mut last_error = String::from("no attempts made");
        for _ in 0..5 {
            let base_port = reserve_discovery_base_port();
            let stop_clone = Arc::clone(&stop);
            let muted_clone = Arc::clone(&muted);
            let metrics_clone = Arc::clone(&metrics);
            let cfg = DiscoveryConfig {
                port: base_port,
                secure_mode: true,
                pair_code: Some(String::from("ABCDEF12")),
                host_id: host_id.clone(),
                host_name: String::from("Studio-PC"),
                bind_ip,
            };
            let (ready_tx, ready_rx) = mpsc::channel();
            let worker = thread::spawn(move || {
                run_discovery_responder_with_ready(
                    stop_clone,
                    cfg,
                    muted_clone,
                    metrics_clone,
                    Some(ready_tx),
                )
            });
            match ready_rx.recv_timeout(Duration::from_secs(5)) {
                Ok(Ok(())) => return (base_port, worker),
                Ok(Err(err)) => {
                    last_error = err;
                    let _ = worker.join();
                }
                Err(err) => {
                    last_error = format!("ready wait failed: {err}");
                    stop.store(true, Ordering::Relaxed);
                    let _ = worker.join();
                    stop.store(false, Ordering::Relaxed);
                }
            }
        }
        panic!("could not start discovery responder for test: {last_error}");
    }

    #[test]
    fn discovery_responder_replies() {
        let _guard = DISCOVERY_TEST_LOCK.lock().unwrap_or_else(|e| e.into_inner());
        let stop = Arc::new(AtomicBool::new(false));
        let muted = Arc::new(AtomicBool::new(false));
        let metrics = Arc::new(RuntimeMetrics::default());
        let host_id = String::from("0123456789abcdef0123456789abcdef");
        let (base_port, worker) = spawn_discovery_responder_for_test(
            Arc::clone(&stop),
            Arc::clone(&muted),
            Arc::clone(&metrics),
            host_id.clone(),
            Some(Ipv4Addr::LOCALHOST),
        );

        let socket = UdpSocket::bind(("127.0.0.1", 0)).expect("bind requester");
        socket
            .set_read_timeout(Some(Duration::from_millis(300)))
            .expect("timeout");

        // Probe targeting a different hostId must be ignored.
        let wrong_target = serde_json::json!({
            "kind": "discover",
            "protocol": PROTOCOL_NAME,
            "targetHostId": "ffffffffffffffffffffffffffffffff",
            "deviceName": "Other Phone"
        });
        socket
            .send_to(
                &serde_json::to_vec(&wrong_target).expect("serialize wrong"),
                ("127.0.0.1", base_port + DISCOVERY_PORT_OFFSET),
            )
            .expect("send wrong target");

        let nonce = "deadbeefcafebabe";
        let request = serde_json::json!({
            "kind": "discover",
            "protocol": PROTOCOL_NAME,
            "targetHostId": host_id,
            "nonce": nonce,
            "deviceName": "Pixel 9"
        });
        let payload = serde_json::to_vec(&request).expect("serialize request");
        socket
            .send_to(&payload, ("127.0.0.1", base_port + DISCOVERY_PORT_OFFSET))
            .expect("send request");

        let mut response_found = None;
        let mut buffer = [0_u8; 2048];
        let mut attempts = 1_usize;
        for _ in 0..10 {
            match socket.recv_from(&mut buffer) {
                Ok((size, _)) => {
                    let response: serde_json::Value =
                        serde_json::from_slice(&buffer[..size]).expect("decode response");
                    if response["kind"] == "discover_response" {
                        response_found = Some(response);
                        break;
                    }
                }
                Err(error)
                    if error.kind() == std::io::ErrorKind::WouldBlock
                        || error.kind() == std::io::ErrorKind::TimedOut =>
                {
                    if worker.is_finished() {
                        let res = worker.join().expect("join finished worker");
                        panic!("discovery worker exited early: {res:?}");
                    }
                    attempts += 1;
                    socket
                        .send_to(&payload, ("127.0.0.1", base_port + DISCOVERY_PORT_OFFSET))
                        .expect("resend request");
                }
                Err(error) => panic!("receive response: {error:?}"),
            }
        }

        let response = response_found.expect("discovery response packet");
        assert_eq!(response["protocol"], PROTOCOL_NAME);
        assert_eq!(response["hostId"], host_id);
        assert_eq!(response["name"], "Studio-PC");
        assert_eq!(response["port"], base_port);
        assert_eq!(response["secureRequired"], true);
        assert_eq!(response["preferredIp"], "127.0.0.1");
        assert_eq!(
            response["proof"],
            compute_discovery_proof("ABCDEF12", &host_id, base_port, nonce)
        );
        let req_count = metrics.discovery_requests.load(Ordering::Relaxed);
        assert!(
            (1..=attempts).contains(&req_count),
            "expected discovery_requests in 1..={attempts}, got {req_count}"
        );
        assert_eq!(
            metrics
                .known_device_names
                .lock()
                .expect("names lock")
                .get("127.0.0.1")
                .map(String::as_str),
            Some("Pixel 9")
        );

        stop.store(true, Ordering::Relaxed);
        let join_result = worker.join().expect("join worker");
        assert!(join_result.is_ok(), "discovery worker should stop cleanly");
    }

    #[test]
    fn classify_firewall_status_detects_block_warning_and_ok() {
        let blocked = classify_firewall_status("Private", true, true, true, 49000, 49001);
        assert_eq!(blocked.status, "blocked");

        let missing = classify_firewall_status("Private", true, false, false, 49000, 49001);
        assert_eq!(missing.status, "warning");
        assert!(missing.fix_command.contains("49000"));
        assert!(missing.fix_command.contains("49001"));

        let public_allowed = classify_firewall_status("Public", true, true, false, 49000, 49001);
        assert_eq!(public_allowed.status, "ok");
        assert_eq!(public_allowed.reason_code, "allowed_public");

        let private_allowed = classify_firewall_status("Private", true, true, false, 49000, 49001);
        assert_eq!(private_allowed.status, "ok");

        let disabled = classify_firewall_status("Public", false, false, false, 49000, 49001);
        assert_eq!(disabled.status, "ok");
    }

    #[test]
    fn resampler_preserves_stereo_and_converts_rates() {
        // Stereo -> Stereo at same rate preserves distinct L/R channels.
        let stereo_in = vec![0.25_f32, -0.75, 0.5, -0.5, 0.1, 0.9];
        let same_rate = convert_and_resample_interleaved(&stereo_in, 2, 48_000, 2, 48_000);
        assert_eq!(same_rate, stereo_in);

        // Mono -> Stereo duplicates sample to both channels.
        let mono_in = vec![0.4_f32, -0.6];
        let mono_to_stereo = convert_and_resample_interleaved(&mono_in, 1, 48_000, 2, 48_000);
        assert_eq!(mono_to_stereo, vec![0.4, 0.4, -0.6, -0.6]);

        // Stereo -> Mono averages L and R.
        let stereo_to_mono = convert_and_resample_interleaved(&[0.8_f32, 0.2], 2, 48_000, 1, 48_000);
        assert_eq!(stereo_to_mono.len(), 1);
        assert!((stereo_to_mono[0] - 0.5).abs() < 1e-5);

        // 48 kHz -> 96 kHz roughly doubles frames across chunks with continuity.
        let chunk_a = vec![0.0_f32, 0.0, 1.0, 1.0];
        let chunk_b = vec![0.5_f32, -0.5, 0.0, 0.0];
        let mut r96 = ResamplerState::default();
        let out_a = r96.process(&chunk_a, 2, 48_000, 2, 96_000);
        let out_b = r96.process(&chunk_b, 2, 48_000, 2, 96_000);
        assert_eq!(out_a.len() / 2 + out_b.len() / 2, 6);
        assert_eq!(out_a.len() % 2, 0);
        assert_eq!(out_b.len() % 2, 0);

        // 48 kHz -> 44.1 kHz produces expected frame count ratio.
        let mut r44 = ResamplerState::default();
        let long_mono = vec![0.25_f32; 4800];
        let out_44 = r44.process(&long_mono, 1, 48_000, 1, 44_100);
        let diff = (out_44.len() as isize - 4410).abs();
        assert!(diff <= 2, "expected ~4410 frames, got {}", out_44.len());
    }

    #[test]
    fn classify_virtual_audio_devices_detects_vbcable_and_default_switch() {
        let speakers = vec![String::from("Speakers (Realtek Audio)")];
        let none_status =
            classify_virtual_audio_devices(&speakers, Some(String::from("Speakers (Realtek Audio)")));
        assert!(!none_status.has_virtual_device);
        assert!(none_status.recommended_device.is_none());
        assert!(!none_status.default_is_virtual);

        let mixed = vec![
            String::from("VoiceMeeter Input (VB-Audio VoiceMeeter VAIO)"),
            String::from("Speakers (Realtek Audio)"),
            String::from("CABLE Input (VB-Audio Virtual Cable)"),
        ];
        let detected = classify_virtual_audio_devices(
            &mixed,
            Some(String::from("CABLE Input (VB-Audio Virtual Cable)")),
        );
        assert!(detected.has_virtual_device);
        assert_eq!(
            detected.recommended_device.as_deref(),
            Some("CABLE Input (VB-Audio Virtual Cable)")
        );
        assert_eq!(detected.detected_virtual_devices.len(), 2);
        assert!(detected.default_is_virtual);
    }

    #[test]
    fn desktop_settings_roundtrip_and_defaults() {
        let default_norm = DesktopSettings::default().normalized();
        assert_eq!(default_norm.port, DEFAULT_PORT);
        assert_eq!(default_norm.max_buffer_ms, DEFAULT_MAX_BUFFER_MS);
        assert_eq!(default_norm.gain_percent, 100);
        assert!(default_norm.close_to_tray);
        assert!(default_norm.pair_code.len() >= 6);
        assert_eq!(default_norm.host_id.len(), 32);
        assert!(default_norm.selected_interface.is_empty());
        assert_eq!(default_norm.language, "auto");
        assert_eq!(default_norm.theme, "auto");

        let custom = DesktopSettings {
            port: 49500,
            selected_device: String::from("CABLE Input (VB-Audio Virtual Cable)"),
            selected_interface: String::from("Wi-Fi"),
            host_id: String::from("0123456789abcdef0123456789abcdef"),
            secure_mode: true,
            pair_code: String::from("TEST1234"),
            jitter_startup_packets: 6,
            jitter_max_pending_packets: 40,
            max_buffer_ms: 450,
            gain_percent: 250, // clamped to 200
            auto_start_receiver: true,
            close_to_tray: false,
            start_minimized: true,
            language: String::from("pt-BR"),
            theme: String::from("dark"),
        };
        let temp_path = std::env::temp_dir().join(format!(
            "micowireless-settings-test-{}.json",
            std::process::id()
        ));
        let normalized = custom.normalized();
        assert_eq!(normalized.gain_percent, MAX_GAIN_PERCENT);
        save_settings_to_path(Some(&temp_path), &normalized).expect("save settings");
        let reloaded = load_settings_from_path(Some(&temp_path));
        let _ = std::fs::remove_file(&temp_path);
        assert_eq!(reloaded, normalized);
    }

    #[test]
    fn discovery_responder_handles_ping_pong_and_rtt() {
        let _guard = DISCOVERY_TEST_LOCK.lock().unwrap_or_else(|e| e.into_inner());
        let stop = Arc::new(AtomicBool::new(false));
        let muted = Arc::new(AtomicBool::new(true));
        let metrics = Arc::new(RuntimeMetrics::default());
        let (base_port, worker) = spawn_discovery_responder_for_test(
            Arc::clone(&stop),
            Arc::clone(&muted),
            Arc::clone(&metrics),
            String::from("0123456789abcdef0123456789abcdef"),
            None,
        );

        let socket = UdpSocket::bind(("127.0.0.1", 0)).expect("bind pinger");
        socket
            .set_read_timeout(Some(Duration::from_millis(300)))
            .expect("timeout");

        let ping = serde_json::json!({
            "kind": "ping",
            "protocol": PROTOCOL_NAME,
            "sentAtMs": 123456,
            "lastRttMs": 18,
            "deviceName": "Galaxy S24"
        });
        let payload = serde_json::to_vec(&ping).expect("serialize ping");

        let mut buffer = [0_u8; 2048];
        let mut pong_found = None;
        for _ in 0..10 {
            socket
                .send_to(&payload, ("127.0.0.1", base_port + DISCOVERY_PORT_OFFSET))
                .expect("send ping");
            match socket.recv_from(&mut buffer) {
                Ok((size, _)) => {
                    let pong: serde_json::Value =
                        serde_json::from_slice(&buffer[..size]).expect("decode pong");
                    if pong["kind"] == "pong" {
                        pong_found = Some(pong);
                        break;
                    }
                }
                Err(error)
                    if error.kind() == std::io::ErrorKind::WouldBlock
                        || error.kind() == std::io::ErrorKind::TimedOut =>
                {
                    if worker.is_finished() {
                        let res = worker.join().expect("join finished worker");
                        panic!("discovery worker exited early: {res:?}");
                    }
                }
                Err(error) => panic!("receive pong: {error:?}"),
            }
        }
        let pong = pong_found.expect("receive pong before retry limit");
        assert_eq!(pong["kind"], "pong");
        assert_eq!(pong["protocol"], PROTOCOL_NAME);
        assert_eq!(pong["sentAtMs"], 123456);
        assert_eq!(pong["running"], true);
        assert_eq!(pong["muted"], true);
        assert!(metrics.has_rtt.load(Ordering::Relaxed));
        assert_eq!(metrics.last_rtt_ms.load(Ordering::Relaxed), 18);
        assert_eq!(
            metrics
                .known_device_names
                .lock()
                .expect("names lock")
                .get("127.0.0.1")
                .map(String::as_str),
            Some("Galaxy S24")
        );

        stop.store(true, Ordering::Relaxed);
        let join_result = worker.join().expect("join worker");
        assert!(join_result.is_ok(), "discovery worker should stop cleanly");
    }

    #[test]
    fn opus_roundtrip_encrypted_mow2_packet() {
        use rusty_opus::{Application, OpusEncoder};

        let key = derive_pairing_key("OPUS1234");
        for channels in [1_usize, 2_usize] {
            let mut encoder =
                OpusEncoder::new(48_000, channels, Application::Voip).expect("opus encoder");
            let frame_size = 960; // 20ms @ 48kHz
            let mut pcm_in = vec![0.0_f32; frame_size * channels];
            for i in 0..frame_size {
                let sample = (i as f32 * 440.0 * 2.0 * std::f32::consts::PI / 48_000.0).sin() * 0.4;
                for ch in 0..channels {
                    pcm_in[i * channels + ch] = sample;
                }
            }
            let mut encoded = vec![0_u8; 1500];
            let encoded_len = encoder
                .encode(&pcm_in, frame_size, &mut encoded)
                .expect("encode opus");
            encoded.truncate(encoded_len);

            let mut header = [0_u8; PROTOCOL_HEADER_LEN];
            header[0..4].copy_from_slice(&PROTOCOL_MAGIC);
            header[4] = PROTOCOL_VERSION;
            header[5] = PROTOCOL_FLAG_ENCRYPTED;
            let payload_len = encoded.len() + 16;
            header[6..8].copy_from_slice(&(payload_len as u16).to_le_bytes());
            header[8..12].copy_from_slice(&42_u32.to_le_bytes());
            header[12..20].copy_from_slice(&777_u64.to_le_bytes());
            header[20..24].copy_from_slice(&48_000_u32.to_le_bytes());
            header[24..26].copy_from_slice(&(channels as u16).to_le_bytes());
            header[26..28].copy_from_slice(&PROTOCOL_PAYLOAD_OPUS.to_le_bytes());

            let cipher = ChaCha20Poly1305::new_from_slice(&key).expect("cipher");
            let nonce = build_nonce(777, 42);
            let ciphertext = cipher
                .encrypt(
                    Nonce::from_slice(&nonce),
                    chacha20poly1305::aead::Payload {
                        msg: &encoded,
                        aad: &header,
                    },
                )
                .expect("encrypt opus");

            let mut packet = Vec::with_capacity(PROTOCOL_HEADER_LEN + ciphertext.len());
            packet.extend_from_slice(&header);
            packet.extend_from_slice(&ciphertext);

            let parsed = parse_stream_packet(&packet, true, Some(&key)).expect("parse opus");
            assert_eq!(parsed.payload_format, PROTOCOL_PAYLOAD_OPUS);
            assert_eq!(parsed.channels, channels as u16);
            let AudioFrame::Opus(opus_bytes) = parsed.frame else {
                panic!("expected Opus frame");
            };

            let mut decoder = OpusDecoder::new(48_000, channels).expect("opus decoder");
            let mut decoded = vec![0.0_f32; OPUS_MAX_FRAME_SIZE * channels];
            let frames = decoder
                .decode(&opus_bytes, OPUS_MAX_FRAME_SIZE, &mut decoded)
                .expect("decode opus");
            assert_eq!(frames, frame_size);

            // Confirm PLC returns valid frame count on empty slice.
            let plc_frames = decoder
                .decode(&[], frame_size, &mut decoded)
                .expect("opus plc");
            assert_eq!(plc_frames, frame_size);
        }
    }

    #[test]
    fn discovery_proof_hmac_matches_known_vector() {
        let proof = compute_discovery_proof(
            "ABCDEF12",
            "0123456789abcdef0123456789abcdef",
            49000,
            "deadbeefcafebabe",
        );
        assert_eq!(
            proof,
            "4ccbf2fde2a7dba33a94813fcd672e3908f7360ae40605ff3af9f0c2f4d69426"
        );
        let wrong = compute_discovery_proof(
            "WRONG123",
            "0123456789abcdef0123456789abcdef",
            49000,
            "deadbeefcafebabe",
        );
        assert_ne!(proof, wrong);
    }

    #[test]
    fn resolve_interface_ipv4_handles_auto_and_missing() {
        let interfaces = vec![
            NetworkInterfaceInfo {
                name: String::from("Wi-Fi"),
                ip: String::from("192.168.1.50"),
            },
            NetworkInterfaceInfo {
                name: String::from("Ethernet"),
                ip: String::from("10.0.0.15"),
            },
        ];
        assert!(resolve_interface_ipv4_from_list("", &interfaces)
            .expect("empty auto")
            .is_none());
        assert!(resolve_interface_ipv4_from_list("auto", &interfaces)
            .expect("auto")
            .is_none());
        assert_eq!(
            resolve_interface_ipv4_from_list("wi-fi", &interfaces).expect("wifi"),
            Some((String::from("Wi-Fi"), Ipv4Addr::new(192, 168, 1, 50)))
        );
        assert!(resolve_interface_ipv4_from_list("CorporateVPN", &interfaces).is_err());

        // Sanity check live OS interface names are non-empty friendly names (not raw GUIDs).
        for iface in list_network_interfaces_internal() {
            assert!(!iface.name.is_empty());
            assert!(!iface.ip.is_empty());
        }
    }

    #[test]
    fn firewall_status_includes_reason_codes() {
        assert_eq!(
            classify_firewall_status("Private", true, true, true, 49000, 49001).reason_code,
            "blocked_rule"
        );
        assert_eq!(
            classify_firewall_status("Private", true, false, false, 49000, 49001).reason_code,
            "missing_rule"
        );
        assert_eq!(
            classify_firewall_status("Public", true, true, false, 49000, 49001).reason_code,
            "allowed_public"
        );
        assert_eq!(
            classify_firewall_status("Private", true, true, false, 49000, 49001).reason_code,
            "allowed_private"
        );
        assert_eq!(
            classify_firewall_status("Public", false, false, false, 49000, 49001).reason_code,
            "firewall_disabled"
        );
    }
}
