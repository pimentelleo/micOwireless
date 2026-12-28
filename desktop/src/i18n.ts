export type LanguagePref = "auto" | "en" | "pt-BR";
export type ResolvedLanguage = "en" | "pt-BR";
export type ThemePref = "auto" | "light" | "dark";

export function resolveLanguage(pref: LanguagePref): ResolvedLanguage {
  if (pref === "en" || pref === "pt-BR") {
    return pref;
  }
  const sys = (typeof navigator !== "undefined" ? navigator.language : "en").toLowerCase();
  return sys.startsWith("pt") ? "pt-BR" : "en";
}

export type Translation = {
  subtitle: string;
  langAuto: string;
  langPt: string;
  langEn: string;
  themeAuto: string;
  themeLight: string;
  themeDark: string;
  portableBadge: string;
  checkUpdates: string;
  checkingUpdates: string;
  updateAvailableTitle: (version: string) => string;
  updateAvailableBodyFallback: (version: string) => string;
  updateAvailableMsg: (version: string) => string;
  upToDate: string;
  updateCheckFailed: (err: string) => string;
  downloadingUpdate: (version: string) => string;
  installingUpdate: string;
  updateFailed: (err: string) => string;
  updatingPercent: (pct: number) => string;
  updatingGeneric: string;
  openReleasePage: string;
  installUpdate: string;
  later: string;

  tabHome: string;
  tabPair: string;
  tabSettings: string;
  tabDiagnostics: string;

  studioBadge: string;
  channelLabel: string;
  onAir: string;
  inputLevelCode: string;
  gainCode: string;
  virtualOutputCode: string;
  networkInterfaceCode: string;
  appearanceTitle: string;
  themeLabel: string;
  languageLabel: string;
  updatesTitle: string;
  currentVersionLabel: string;

  alertFixNow: string;
  alertOpenSettings: string;
  alertOpenDiagnostics: string;

  pairQrTitle: string;
  pairQrSubtitle: string;
  pcNameChip: string;
  showQr: string;
  hideQr: string;
  qrNoLanIp: string;
  copyPairCode: string;
  copied: string;
  latencyChip: string;
  manualSectionTitle: string;
  manualSectionHint: string;
  manualOpenSummary: string;

  virtualMicTitle: string;
  virtualMicReady: string;
  virtualMicMissing: string;
  virtualMicDefaultWarn: string;
  virtualMicBodyMissing: string;
  virtualMicBodyReady: (devices: string) => string;
  virtualMicDefaultSwitchWarn: (defaultDev: string) => string;
  virtualMicRebootHint: string;
  virtualMicCreditPrefix: string;
  virtualMicCreditLink: string;
  openVbCablePage: string;
  installVbCable: string;
  installingVbCable: string;
  openSoundSettings: string;
  vbCableInstalledNotice: string;
  vbCableInstalledDefaultWarn: string;

  networkInterfaceLabel: string;
  networkInterfaceAuto: string;
  networkInterfaceOffline: (name: string) => string;
  refreshInterfaces: string;
  networkInterfaceHint: string;
  boundInterfaceChip: string;
  noticeInterfacesRefreshed: string;

  codecOpus: string;
  codecPcm16: string;
  storeBadge: string;

  connectionTitle: string;
  udpPortLabel: string;
  discoveryPortHint: string;
  outputDeviceLabel: string;
  defaultSystemOutput: string;
  refreshDevices: string;
  speakerWarnTitle: string;
  speakerWarnBody: string;
  startReceiver: string;
  stopReceiver: string;
  mute: string;
  unmute: string;
  micLevelLabel: string;
  mutedChip: string;
  gainLabel: string;
  resetGain: string;

  behaviorTitle: string;
  autoStartReceiverLabel: string;
  autoStartReceiverHint: string;
  closeToTrayLabel: string;
  closeToTrayHint: string;
  autostartWindowsLabel: string;
  autostartWindowsHint: string;
  autostartStoreHint: string;
  openStartupSettings: string;
  startMinimizedLabel: string;
  startMinimizedHint: string;

  tuningTitle: string;
  jitterStartupLabel: string;
  jitterStartupHint: string;
  jitterMaxPendingLabel: string;
  jitterMaxPendingHint: string;
  maxBufferMsLabel: string;
  maxBufferMsHint: string;

  securityTitle: string;
  secureModeLabel: string;
  pairCodeLabel: string;
  regenerate: string;
  pairCodeHint: string;

  desktopIpsTitle: string;

  connectedPhoneTitle: string;
  phoneConnected: string;
  phoneSignalLost: (secs: number) => string;
  phoneGenericName: string;
  mono: string;
  stereo: string;
  encrypted: string;
  unencrypted: string;
  sessionLabel: string;
  waitingPhone: (port: string) => string;
  waitingPhoneFirewallHint: string;
  startToAcceptPhone: string;

  firewallTitle: string;
  fwChecking: string;
  fwAllowed: string;
  fwBlocked: string;
  fwNeedsRule: string;
  fwUnknown: string;
  fwNetwork: string;
  fwPorts: string;
  fwCheckingSummary: string;
  fwRecheck: string;
  fwAllowAdmin: string;
  fwWaitingUac: string;
  fwManualSummary: string;
  fwUpdatedNotice: (port: number, discPort: number) => string;
  fwSummaryByReason: (reason: string, netCat: string, port: number, discPort: number) => string;

  statusTitle: string;
  live: string;
  idle: string;
  waiting: string;
  packetsIn: string;
  discoveryPings: string;
  packetsDropped: string;
  samplesDropped: string;
  decryptFailures: string;
  parseErrors: string;
  outputChip: string;
  outputFormatChip: string;
  jitterChip: string;
  bufferChip: string;

  noticeInitial: string;
  noticeReceiverOnline: (port: number, s: number, m: number, b: number, disc: number) => string;
  noticeReceiverStopped: string;
  noticeDevicesRefreshed: string;

  errInvalidPort: string;
  errPairCodeLen: string;
  errJitterStartupRange: string;
  errJitterMaxPendingRange: string;
  errJitterOrder: string;
  errBufferRange: string;
};

const en: Translation = {
  subtitle: "Encrypted wireless microphone receiver for Windows.",
  langAuto: "Auto",
  langPt: "PT-BR",
  langEn: "EN",
  themeAuto: "Auto",
  themeLight: "Light",
  themeDark: "Dark",
  portableBadge: "Portable",
  checkUpdates: "Check for Updates",
  checkingUpdates: "Checking…",
  updateAvailableTitle: (v) => `Update Available — v${v}`,
  updateAvailableBodyFallback: (v) => `A newer version (v${v}) is ready to install.`,
  updateAvailableMsg: (v) => `Version v${v} is available.`,
  upToDate: "You are already on the latest version.",
  updateCheckFailed: (err) => `Could not check for updates: ${err}`,
  downloadingUpdate: (v) => `Downloading v${v}…`,
  installingUpdate: "Installing update and restarting…",
  updateFailed: (err) => `Update failed: ${err}`,
  updatingPercent: (p) => `Updating… ${p}%`,
  updatingGeneric: "Updating…",
  openReleasePage: "Open Release Page",
  installUpdate: "Download & Install Update",
  later: "Later",

  tabHome: "Channel",
  tabPair: "Pair QR",
  tabSettings: "Settings",
  tabDiagnostics: "Diagnostics",

  studioBadge: "STUDIO",
  channelLabel: "CHANNEL 01 · MOBILE",
  onAir: "ON AIR",
  inputLevelCode: "INPUT LEVEL",
  gainCode: "GAIN",
  virtualOutputCode: "VIRTUAL OUTPUT",
  networkInterfaceCode: "NETWORK INTERFACE",
  appearanceTitle: "Appearance & Language",
  themeLabel: "Theme",
  languageLabel: "Language",
  updatesTitle: "Software Updates",
  currentVersionLabel: "Installed version",

  alertFixNow: "Fix now",
  alertOpenSettings: "Open Settings",
  alertOpenDiagnostics: "Open Diagnostics",

  pairQrTitle: "Pair Phone (QR Code)",
  pairQrSubtitle: "Scan once in Android's Paired Computers. No IP or manual setup required — it reconnects automatically across Wi-Fi, USB Tethering, and Hotspot.",
  pcNameChip: "Computer",
  showQr: "Show QR Code",
  hideQr: "Hide QR Code",
  qrNoLanIp: "No LAN IPv4 detected. Connect PC and phone to the same Wi-Fi.",
  copyPairCode: "Copy Code",
  copied: "Copied!",
  latencyChip: "Latency",
  manualSectionTitle: "Manual Connection & Security (Advanced)",
  manualSectionHint:
    "Normal pairing uses only the QR Code on Home. Expand this menu only if you need manual IP / Port / Pair Code setup (e.g. VPN/Tailscale or a phone without a camera).",
  manualOpenSummary: "Configure manual connection details",

  virtualMicTitle: "Virtual Microphone (VB-CABLE)",
  virtualMicReady: "Ready",
  virtualMicMissing: "Recommended",
  virtualMicDefaultWarn: "Default Output Changed",
  virtualMicBodyMissing:
    "No virtual audio cable was found. To use your phone as a microphone in Discord, Meet, Zoom, or OBS without speaker feedback, install VB-CABLE.",
  virtualMicBodyReady: (devices) => `Detected virtual audio cable(s): ${devices}`,
  virtualMicDefaultSwitchWarn: (dev) =>
    `Windows default playback is currently set to "${dev}". If you cannot hear your PC audio, open Windows Sound Settings and switch your default output back to your speakers or headphones.`,
  virtualMicRebootHint:
    "Tip: After installing or updating VB-CABLE, restarting Windows is recommended so every app recognizes the new virtual microphone.",
  virtualMicCreditPrefix: "VB-CABLE is free donationware developed by VB-Audio — ",
  virtualMicCreditLink: "vb-cable.com",
  openVbCablePage: "Open VB-CABLE Website",
  installVbCable: "Install VB-CABLE (Admin)",
  installingVbCable: "Downloading & installing…",
  openSoundSettings: "Open Windows Sound Settings",
  vbCableInstalledNotice:
    "VB-CABLE setup finished. Restart Windows if the new microphone does not appear yet.",
  vbCableInstalledDefaultWarn:
    "VB-CABLE setup finished, and Windows switched your default playback device to it. Open Windows Sound Settings to restore your speakers/headphones.",

  networkInterfaceLabel: "Network Interface",
  networkInterfaceAuto: "Automatic (All interfaces)",
  networkInterfaceOffline: (name) => `${name} (offline)`,
  refreshInterfaces: "Refresh",
  networkInterfaceHint:
    "Pin a specific interface (e.g. Wi-Fi or USB Tethering) to bypass a corporate VPN, or leave on Automatic.",
  boundInterfaceChip: "Interface",
  noticeInterfacesRefreshed: "Network interfaces refreshed.",

  codecOpus: "Opus",
  codecPcm16: "PCM16",
  storeBadge: "Store",

  connectionTitle: "Live Microphone",
  udpPortLabel: "UDP Port",
  discoveryPortHint: "Mobile discovery & heartbeat listen on UDP",
  outputDeviceLabel: "Output Device",
  defaultSystemOutput: "Default system output",
  refreshDevices: "Refresh",
  speakerWarnTitle: "Selected output is not a virtual cable",
  speakerWarnBody:
    "Routing phone audio directly to speakers can cause echo/feedback and will not appear as a microphone in Discord or Meet. Select a virtual cable (e.g. CABLE Input).",
  startReceiver: "Start Receiver",
  stopReceiver: "Stop Receiver",
  mute: "Mute",
  unmute: "Unmute",
  micLevelLabel: "Input Level",
  mutedChip: "Muted",
  gainLabel: "Gain",
  resetGain: "Reset 100%",

  behaviorTitle: "Desktop Behavior & Preferences",
  autoStartReceiverLabel: "Start receiver automatically when app opens",
  autoStartReceiverHint: "Keeps your wireless mic ready immediately without clicking Start.",
  closeToTrayLabel: "Minimize to system tray when closing window",
  closeToTrayHint: "Prevents accidentally dropping your mic during calls. Use Tray > Quit to exit.",
  autostartWindowsLabel: "Start with Windows",
  autostartWindowsHint: "Launches micOwireless Desktop automatically when you sign in.",
  autostartStoreHint: "On Microsoft Store builds, Windows manages startup apps natively in Settings > Apps > Startup.",
  openStartupSettings: "Windows Startup Settings",
  startMinimizedLabel: "Start minimized to tray on Windows sign-in",
  startMinimizedHint: "Runs silently in the background when launched via Windows autostart.",

  tuningTitle: "Receiver Tuning (Experimental)",
  jitterStartupLabel: "Jitter Startup Packets",
  jitterStartupHint: "Lower = lower latency, higher = smoother under unstable Wi-Fi.",
  jitterMaxPendingLabel: "Jitter Max Pending Packets",
  jitterMaxPendingHint: "Safety window for out-of-order packets before silence insertion.",
  maxBufferMsLabel: "Max Output Buffer (ms)",
  maxBufferMsHint: "Higher values prevent crackling on bad networks but increase delay.",

  securityTitle: "Security & Pairing",
  secureModeLabel: "Secure mode (ChaCha20-Poly1305)",
  pairCodeLabel: "Pair Code",
  regenerate: "Regenerate",
  pairCodeHint: "Saved automatically. Use this same code on the mobile app.",

  desktopIpsTitle: "Desktop IPs",

  connectedPhoneTitle: "Connected Phone",
  phoneConnected: "Connected",
  phoneSignalLost: (s) => `Signal lost (${s}s ago)`,
  phoneGenericName: "Android phone",
  mono: "Mono",
  stereo: "Stereo",
  encrypted: "Encrypted",
  unencrypted: "Unencrypted",
  sessionLabel: "Session",
  waitingPhone: (port) => `Waiting for phone connection on UDP ${port}…`,
  waitingPhoneFirewallHint: " No packets received yet — check Windows Firewall.",
  startToAcceptPhone: "Start receiver to accept phone connections.",

  firewallTitle: "Windows Firewall & Diagnostics",
  fwChecking: "Checking…",
  fwAllowed: "Allowed",
  fwBlocked: "Blocked",
  fwNeedsRule: "Needs Rule",
  fwUnknown: "Unknown",
  fwNetwork: "Network",
  fwPorts: "Ports",
  fwCheckingSummary: "Checking Windows Firewall status for UDP audio and discovery ports…",
  fwRecheck: "Re-check Firewall",
  fwAllowAdmin: "Allow in Firewall (Admin)",
  fwWaitingUac: "Waiting for UAC…",
  fwManualSummary: "Manual PowerShell command (Admin)",
  fwUpdatedNotice: (p, d) => `Windows Firewall rules updated for UDP ${p} and ${d}.`,
  fwSummaryByReason: (reason, netCat, p, d) => {
    switch (reason) {
      case "blocked_rule":
        return `An explicit Windows Firewall Block rule is blocking micOwireless Desktop. Click 'Allow in Firewall (Admin)' to replace it and open UDP ${p}/${d}.`;
      case "firewall_disabled":
        return `Windows Firewall is disabled on the ${netCat} profile. UDP ${p}/${d} are not blocked by Windows Firewall.`;
      case "allowed_public":
        return `Windows Firewall allows inbound UDP ${p}/${d} on the Public profile (works for USB Tethering, Wi-Fi Hotspot, and public networks).`;
      case "allowed_private":
        return `Windows Firewall allows inbound traffic for micOwireless on UDP ${p}/${d} (${netCat} network).`;
      case "unsupported_os":
        return "Automatic firewall inspection is only supported on Windows.";
      default:
        return `No inbound allow rule was found for UDP ${p}/${d} or this executable. If your phone cannot discover or stream, click 'Allow in Firewall (Admin)'.`;
    }
  },

  statusTitle: "Receiver Telemetry",
  live: "Live",
  idle: "Idle",
  waiting: "Waiting",
  packetsIn: "Packets In",
  discoveryPings: "Discovery Pings",
  packetsDropped: "Packets Dropped",
  samplesDropped: "Samples Dropped",
  decryptFailures: "Decrypt Failures",
  parseErrors: "Parse Errors",
  outputChip: "Output",
  outputFormatChip: "Output Format",
  jitterChip: "Jitter",
  bufferChip: "Buffer",

  noticeInitial: "Start receiver, then scan the QR code or tap Discover in the mobile app.",
  noticeReceiverOnline: (p, s, m, b, d) =>
    `Receiver online on UDP ${p} (jitter ${s}/${m}, buffer ${b} ms). Discovery/heartbeat on UDP ${d}.`,
  noticeReceiverStopped: "Receiver stopped.",
  noticeDevicesRefreshed: "Output devices refreshed.",

  errInvalidPort: "UDP port must be between 1 and 65534.",
  errPairCodeLen: "Pair code must contain at least 6 characters.",
  errJitterStartupRange: "Jitter startup packets must be between 1 and 24.",
  errJitterMaxPendingRange: "Jitter max pending packets must be between 4 and 256.",
  errJitterOrder: "Jitter startup packets cannot exceed max pending packets.",
  errBufferRange: "Max output buffer must be between 100 and 10000 ms.",
};

const ptBR: Translation = {
  subtitle: "Receptor de microfone sem fio criptografado para Windows.",
  langAuto: "Auto",
  langPt: "PT-BR",
  langEn: "EN",
  themeAuto: "Auto",
  themeLight: "Claro",
  themeDark: "Escuro",
  portableBadge: "Portátil",
  checkUpdates: "Atualizações",
  checkingUpdates: "Verificando…",
  updateAvailableTitle: (v) => `Atualização Disponível — v${v}`,
  updateAvailableBodyFallback: (v) => `Uma nova versão (v${v}) está pronta para instalar.`,
  updateAvailableMsg: (v) => `Versão v${v} disponível.`,
  upToDate: "Você já está na versão mais recente.",
  updateCheckFailed: (err) => `Não foi possível verificar atualizações: ${err}`,
  downloadingUpdate: (v) => `Baixando v${v}…`,
  installingUpdate: "Instalando atualização e reiniciando…",
  updateFailed: (err) => `Falha na atualização: ${err}`,
  updatingPercent: (p) => `Atualizando… ${p}%`,
  updatingGeneric: "Atualizando…",
  openReleasePage: "Abrir Release",
  installUpdate: "Baixar e Instalar",
  later: "Depois",

  tabHome: "Canal",
  tabPair: "Parear QR",
  tabSettings: "Ajustes",
  tabDiagnostics: "Diagnóstico",

  studioBadge: "STUDIO",
  channelLabel: "CANAL 01 · CELULAR",
  onAir: "ON AIR",
  inputLevelCode: "NÍVEL DE ENTRADA",
  gainCode: "GANHO",
  virtualOutputCode: "SAÍDA VIRTUAL",
  networkInterfaceCode: "INTERFACE DE REDE",
  appearanceTitle: "Aparência e Idioma",
  themeLabel: "Tema",
  languageLabel: "Idioma",
  updatesTitle: "Atualizações",
  currentVersionLabel: "Versão instalada",

  alertFixNow: "Resolver agora",
  alertOpenSettings: "Ver Configurações",
  alertOpenDiagnostics: "Ver Diagnóstico",

  pairQrTitle: "Parear Celular (QR Code)",
  pairQrSubtitle: "Escaneie uma vez em Computadores Pareados no Android. Não precisa digitar IP — ele reconecta sozinho em Wi-Fi, USB Tethering e Hotspot.",
  pcNameChip: "Computador",
  showQr: "Mostrar QR Code",
  hideQr: "Ocultar QR Code",
  qrNoLanIp: "Nenhum IPv4 de rede local detectado. Conecte PC e celular no mesmo Wi-Fi.",
  copyPairCode: "Copiar",
  copied: "Copiado!",
  latencyChip: "Latência",
  manualSectionTitle: "Conexão Manual e Segurança (Avançado)",
  manualSectionHint:
    "No uso normal, basta escanear o QR Code na tela Principal. Abra este menu apenas se precisar configurar IP / Porta / Código manualmente (ex.: VPN/Tailscale ou celular sem câmera).",
  manualOpenSummary: "Configurar detalhes da conexão manual",

  virtualMicTitle: "Microfone Virtual (VB-CABLE)",
  virtualMicReady: "Pronto",
  virtualMicMissing: "Recomendado",
  virtualMicDefaultWarn: "Saída Padrão Alterada",
  virtualMicBodyMissing:
    "Nenhum cabo de áudio virtual foi encontrado. Para usar o celular como microfone no Discord, Meet, Zoom ou OBS sem microfonia, instale o VB-CABLE.",
  virtualMicBodyReady: (devices) => `Cabo(s) virtual(is) detectado(s): ${devices}`,
  virtualMicDefaultSwitchWarn: (dev) =>
    `A saída padrão do Windows está definida como "${dev}". Se o PC parecer sem som, abra as Configurações de Som e volte a saída padrão para seu fone ou alto-falante.`,
  virtualMicRebootHint:
    "Dica: Após instalar ou atualizar o VB-CABLE, recomenda-se reiniciar o Windows para que todos os aplicativos reconheçam o microfone virtual.",
  virtualMicCreditPrefix: "VB-CABLE é donationware gratuito desenvolvido pela VB-Audio — ",
  virtualMicCreditLink: "vb-cable.com",
  openVbCablePage: "Abrir Site do VB-CABLE",
  installVbCable: "Instalar VB-CABLE (Admin)",
  installingVbCable: "Baixando e instalando…",
  openSoundSettings: "Abrir Configurações de Som",
  vbCableInstalledNotice:
    "Instalação do VB-CABLE concluída. Reinicie o Windows se o novo microfone ainda não aparecer.",
  vbCableInstalledDefaultWarn:
    "VB-CABLE instalado, mas o Windows trocou sua saída padrão para ele. Abra as Configurações de Som para restaurar seu fone/alto-falante.",

  networkInterfaceLabel: "Interface de Rede",
  networkInterfaceAuto: "Automático (Todas as interfaces)",
  networkInterfaceOffline: (name) => `${name} (offline)`,
  refreshInterfaces: "Atualizar",
  networkInterfaceHint:
    "Escolha uma interface específica (ex.: Wi-Fi ou USB Tethering) para evitar VPN corporativa, ou deixe em Automático.",
  boundInterfaceChip: "Interface",
  noticeInterfacesRefreshed: "Interfaces de rede atualizadas.",

  codecOpus: "Opus",
  codecPcm16: "PCM16",
  storeBadge: "Store",

  connectionTitle: "Microfone ao Vivo",
  udpPortLabel: "Porta UDP",
  discoveryPortHint: "Descoberta e heartbeat escutam em UDP",
  outputDeviceLabel: "Dispositivo de Saída",
  defaultSystemOutput: "Saída padrão do sistema",
  refreshDevices: "Atualizar",
  speakerWarnTitle: "A saída selecionada não é um cabo virtual",
  speakerWarnBody:
    "Enviar o áudio direto para alto-falantes pode gerar microfonia e não aparecerá como microfone no Discord ou Meet. Escolha um cabo virtual (ex.: CABLE Input).",
  startReceiver: "Iniciar Receptor",
  stopReceiver: "Parar Receptor",
  mute: "Silenciar",
  unmute: "Ativar Som",
  micLevelLabel: "Nível de Entrada",
  mutedChip: "Silenciado",
  gainLabel: "Ganho",
  resetGain: "Resetar 100%",

  behaviorTitle: "Comportamento e Preferências",
  autoStartReceiverLabel: "Iniciar receptor automaticamente ao abrir o app",
  autoStartReceiverHint: "Deixa seu microfone sem fio pronto na hora, sem clicar em Iniciar.",
  closeToTrayLabel: "Minimizar para a bandeja ao fechar a janela",
  closeToTrayHint: "Evita derrubar o microfone em chamadas. Use Bandeja > Sair para encerrar.",
  autostartWindowsLabel: "Iniciar com o Windows",
  autostartWindowsHint: "Abre o micOwireless Desktop automaticamente ao fazer login.",
  autostartStoreHint: "Na versão Microsoft Store, o Windows gerencia a inicialização nativamente em Configurações > Aplicativos > Inicialização.",
  openStartupSettings: "Inicialização do Windows",
  startMinimizedLabel: "Iniciar minimizado na bandeja",
  startMinimizedHint: "Inicia discretamente em segundo plano quando aberto pelo Windows.",

  tuningTitle: "Ajustes do Receptor (Experimental)",
  jitterStartupLabel: "Pacotes Iniciais de Jitter",
  jitterStartupHint: "Menor = menor latência; maior = mais estável em Wi-Fi instável.",
  jitterMaxPendingLabel: "Máximo de Pacotes Pendentes",
  jitterMaxPendingHint: "Janela de segurança para pacotes fora de ordem antes de inserir silêncio.",
  maxBufferMsLabel: "Buffer Máximo de Saída (ms)",
  maxBufferMsHint: "Valores maiores evitam estalos em redes ruins, mas aumentam o atraso.",

  securityTitle: "Segurança e Pareamento",
  secureModeLabel: "Modo seguro (ChaCha20-Poly1305)",
  pairCodeLabel: "Código de Pareamento",
  regenerate: "Gerar Novo",
  pairCodeHint: "Salvo automaticamente. Use este mesmo código no aplicativo Android.",

  desktopIpsTitle: "IPs deste PC",

  connectedPhoneTitle: "Celular Conectado",
  phoneConnected: "Conectado",
  phoneSignalLost: (s) => `Sinal perdido (há ${s}s)`,
  phoneGenericName: "Celular Android",
  mono: "Mono",
  stereo: "Estéreo",
  encrypted: "Criptografado",
  unencrypted: "Sem criptografia",
  sessionLabel: "Sessão",
  waitingPhone: (port) => `Aguardando conexão do celular em UDP ${port}…`,
  waitingPhoneFirewallHint: " Nenhum pacote recebido ainda — confira o Firewall do Windows.",
  startToAcceptPhone: "Inicie o receptor para aceitar conexões do celular.",

  firewallTitle: "Firewall do Windows e Diagnóstico",
  fwChecking: "Verificando…",
  fwAllowed: "Liberado",
  fwBlocked: "Bloqueado",
  fwNeedsRule: "Falta Regra",
  fwUnknown: "Desconhecido",
  fwNetwork: "Rede",
  fwPorts: "Portas",
  fwCheckingSummary: "Verificando regras do Firewall do Windows para as portas UDP…",
  fwRecheck: "Reverificar Firewall",
  fwAllowAdmin: "Liberar no Firewall (Admin)",
  fwWaitingUac: "Aguardando UAC…",
  fwManualSummary: "Comando PowerShell manual (Admin)",
  fwUpdatedNotice: (p, d) => `Regras do Firewall do Windows atualizadas para UDP ${p} e ${d}.`,
  fwSummaryByReason: (reason, netCat, p, d) => {
    switch (reason) {
      case "blocked_rule":
        return `Uma regra explícita de bloqueio do Firewall do Windows está impedindo o micOwireless Desktop. Clique em 'Liberar no Firewall (Admin)' para substituí-la e abrir UDP ${p}/${d}.`;
      case "firewall_disabled":
        return `O Firewall do Windows está desativado no perfil ${netCat}. As portas UDP ${p}/${d} não estão bloqueadas pelo Firewall do Windows.`;
      case "allowed_public":
        return `O Firewall do Windows permite tráfego de entrada em UDP ${p}/${d} no perfil Público (funciona em USB Tethering, Hotspot Wi-Fi e redes públicas).`;
      case "allowed_private":
        return `O Firewall do Windows permite tráfego de entrada do micOwireless em UDP ${p}/${d} (rede ${netCat}).`;
      case "unsupported_os":
        return "A inspeção automática de firewall é suportada apenas no Windows.";
      default:
        return `Nenhuma regra de permissão de entrada foi encontrada para UDP ${p}/${d} ou este executável. Se o celular não descobrir ou transmitir, clique em 'Liberar no Firewall (Admin)'.`;
    }
  },

  statusTitle: "Telemetria do Receptor",
  live: "Ao vivo",
  idle: "Parado",
  waiting: "Aguardando",
  packetsIn: "Pacotes Recebidos",
  discoveryPings: "Pings de Descoberta",
  packetsDropped: "Pacotes Descartados",
  samplesDropped: "Amostras Descartadas",
  decryptFailures: "Falhas de Descriptografia",
  parseErrors: "Erros de Pacote",
  outputChip: "Saída",
  outputFormatChip: "Formato de Saída",
  jitterChip: "Jitter",
  bufferChip: "Buffer",

  noticeInitial: "Inicie o receptor e escaneie o QR Code ou toque em Descobrir no celular.",
  noticeReceiverOnline: (p, s, m, b, d) =>
    `Receptor online em UDP ${p} (jitter ${s}/${m}, buffer ${b} ms). Descoberta/heartbeat em UDP ${d}.`,
  noticeReceiverStopped: "Receptor parado.",
  noticeDevicesRefreshed: "Lista de dispositivos de saída atualizada.",

  errInvalidPort: "A porta UDP deve estar entre 1 e 65534.",
  errPairCodeLen: "O código de pareamento deve ter pelo menos 6 caracteres.",
  errJitterStartupRange: "Pacotes iniciais de jitter devem estar entre 1 e 24.",
  errJitterMaxPendingRange: "Máximo de pacotes pendentes deve estar entre 4 e 256.",
  errJitterOrder: "Pacotes iniciais de jitter não podem exceder o máximo pendente.",
  errBufferRange: "O buffer máximo de saída deve estar entre 100 e 10000 ms.",
};

export function getTranslations(pref: LanguagePref): Translation {
  return resolveLanguage(pref) === "pt-BR" ? ptBR : en;
}
