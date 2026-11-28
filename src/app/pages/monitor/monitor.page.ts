import { DatePipe, DecimalPipe, NgTemplateOutlet } from '@angular/common';
import { Component, inject, NgZone } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute, RouterLink } from '@angular/router';
import { ScreenOrientation } from '@capacitor/screen-orientation';
import { EdgeToEdge } from '@capawesome/capacitor-android-edge-to-edge-support';
import { IonContent, IonIcon, Platform } from '@ionic/angular/standalone';
import { addIcons } from 'ionicons';
import { arrowBack, chevronForward, expandOutline, moonOutline, pauseOutline, playOutline, radioOutline, scanOutline, stopOutline, timeOutline } from 'ionicons/icons';
import type { Subscription } from 'rxjs';
import { TranslateService } from '@ngx-translate/core';
import { PreferencesService } from '../../services/preferences.service';
import { AudioService } from '../../services/audio.service';
import { defaults, idle, MonitorService, MonitorSettings, MonitorState, NoiseEvent, Point, Session } from '../../services/monitor.service';
import { VariabiliService } from '../../services/variabili.service';
import { chinese, english } from './monitor-text';
import { SoundChart } from './sound-chart';

const profiles = {
  night: { warning: 50, alarm: 60, delay: 0, hold: 2000, screenOn: true, theme: 'dark' },
  day: { warning: 60, alarm: 70, delay: 0, hold: 1500, screenOn: true, theme: 'system' },
  quiet: { warning: 42, alarm: 52, delay: 250, hold: 1500, screenOn: false, theme: 'system' },
} satisfies Record<string, Partial<MonitorSettings>>;

@Component({
  selector: 'app-monitor', templateUrl: './monitor.page.html', styleUrl: './monitor.page.scss',
  imports: [IonContent, IonIcon, RouterLink, FormsModule, DecimalPipe, DatePipe, NgTemplateOutlet, SoundChart],
})
export class MonitorPage {
  readonly monitor = inject(MonitorService);
  readonly upstream = inject(AudioService);
  private readonly variables = inject(VariabiliService);
  private readonly platform = inject(Platform);
  private readonly zone = inject(NgZone);
  private readonly translate = inject(TranslateService);
  private readonly preferences = inject(PreferencesService);
  readonly mode: 'live' | 'history' | 'settings' = inject(ActivatedRoute).snapshot.data['mode'];
  state: MonitorState = idle;
  draft: MonitorSettings = { ...defaults, bands: [...defaults.bands] };
  points: Point[] = [];
  history: Session[] = [];
  selected?: Session;
  detailPoints: Point[] = [];
  events: NoiseEvent[] = [];
  full = false;
  busy = false;
  loading = true;
  message = '';
  seconds = 60;
  now = Date.now();
  focus = 0;
  readonly ranges = [10, 30, 60, 300, 900, 3600];
  readonly presets = ['night', 'day', 'quiet', 'custom'] as const;
  readonly styles = ['digits', 'traffic', 'panel'] as const;
  readonly themes = ['system', 'light', 'dark', 'black'] as const;
  readonly bands = [0, 1, 2, 3];
  readonly delays = [0, 100, 250, 500, 1000, 2000, 3000, 5000];
  readonly holds = [500, 1000, 2000, 3000, 5000];
  readonly cooldowns = [0, 1000, 2000, 5000, 10000, 30000, 60000];
  readonly releases = [0, 150, 350, 500, 1000, 2000];
  private activeView = false;
  private reading = false;
  private chartRead = 0;
  private timer?: number;
  private back?: Subscription;
  private appliedDisplay = '';
  private detailRequest = 0;

  constructor() {
    addIcons({ arrowBack, chevronForward, expandOutline, moonOutline, pauseOutline, playOutline, radioOutline, scanOutline, stopOutline, timeOutline });
  }

  get zh() { return this.variables.language === 'zh' || this.variables.language.startsWith('zh-'); }
  get t() { return this.zh ? chinese : english; }
  get language() { return this.variables.language; }
  get config() { return this.monitor.settings; }
  get active() { return this.state.started > 0 || this.state.status === 'starting'; }
  get finalizing() {
    return this.state.status === 'stopping' || this.state.status === 'saving'
      || (this.state.started > 0 && this.state.status === 'error');
  }
  get thresholds() { return this.state.started ? this.state : this.config; }
  get viewStart() { return this.now - this.seconds * 1000; }
  get band() {
    const value = this.state.current;
    if (value === null || !Number.isFinite(value)) return -1;
    const index = this.config.bands.findIndex(boundary => value < boundary);
    return index < 0 ? 4 : index;
  }
  get statusText() {
    if (this.state.severity === 2) return this.t.alarming;
    if (this.state.severity === 1) return this.t.warn;
    return [this.t.low, this.t.normal, this.t.notice, this.t.high, this.t.veryHigh][this.band] ?? this.t[this.state.status];
  }
  get levelArc() { return Math.min(1, Math.max(0, ((this.state.current ?? 20) - 20) / 100)) * 100; }
  get alertClass() { return this.state.severity === 2 ? 'alert' : this.state.severity === 1 ? 'warn' : ''; }

  async ionViewWillEnter() {
    this.activeView = true;
    await this.monitor.ready;
    if (!this.activeView) return;
    this.loading = false;
    this.draft = { ...this.config, bands: [...this.config.bands] };
    this.message = '';
    this.display();
    if (this.mode === 'history') await this.loadHistory();
    if (this.mode !== 'live') return;
    if (this.monitor.native) void ScreenOrientation.unlock().catch(() => undefined);
    this.back = this.platform.backButton.subscribeWithPriority(20, (next) => {
      if (this.full) this.setFull(false); else next();
    });
    this.zone.runOutsideAngular(() => {
      this.timer = window.setInterval(() => {
        if (document.visibilityState !== 'hidden') void this.refresh();
      }, 200);
    });
    await this.refresh(true);
  }

  ionViewWillLeave() {
    this.activeView = false;
    if (this.timer !== undefined) window.clearInterval(this.timer);
    this.back?.unsubscribe();
    if (this.mode === 'live') this.setFull(false);
  }

  async refresh(forceCurve = false) {
    if (!this.activeView || this.reading) return;
    this.reading = true;
    try {
      const next = await this.monitor.state();
      if (!this.activeView) return;
      const now = Date.now();
      const redraw = forceCurve || now - this.chartRead >= 1000;
      const change = next.started !== this.state.started;
      const points = this.monitor.native && next.started && (redraw || change)
        ? (await this.monitor.plugin.liveCurve({ seconds: this.seconds })).points : undefined;
      if (!this.activeView) return;
      this.zone.run(() => {
        this.state = { ...idle, ...next };
        switch (next.message) {
          case 'route-empty': this.message = this.t.routeEmpty; break;
          case 'stopped': this.message = this.t.sessionStopped; break;
          case 'route': this.message = next.status === 'error' ? this.t.routeSaved : this.t.routeSaving; break;
          case 'storage': this.message = this.t.storageFailed; break;
          case 'saved': this.message = this.t.sessionSaved; break;
          case 'cleanup-saving': this.message = this.t.cleanupSaving; break;
          default:
            if (next.status === 'error') this.message = this.t.error;
            else if (next.status === 'saving') this.message = '';
        }
        if (next.cleanupPending) this.message = [this.message, this.t.cleanupPending].filter(Boolean).join(' ');
        if (redraw || change) {
          this.chartRead = now;
          this.now = now;
          this.points = points ?? [];
        }
        this.display();
      });
    } catch {
      this.zone.run(() => { this.message = this.t.failed; });
    } finally {
      this.reading = false;
    }
  }

  async start() {
    if (this.upstream.capture || this.upstream.requestingMicrophone) { this.message = this.t.professionalBusy; return; }
    if (!this.monitor.native) { this.message = this.t.nativeOnly; return; }
    this.monitor.launching = true;
    try { await this.command(() => this.monitor.plugin.start({ ...this.config, chinese: this.zh })); }
    finally { this.monitor.launching = false; }
  }

  async command(action: () => Promise<void>) {
    if (this.busy || !this.monitor.native) return;
    this.busy = true;
    this.message = '';
    try { await action(); await this.refresh(true); }
    catch (error) {
      const code = (error as {code?: string})?.code;
      const messages = { permission: this.t.permission, cleanup: this.t.cleanupPending, stopping: this.t.stoppingPending };
      this.message = messages[code as keyof typeof messages] ?? this.t.failed;
    }
    finally { this.busy = false; }
  }

  reset() {
    if (this.state.measured > 0 && window.confirm(this.t.resetConfirm)) void this.command(() => this.monitor.plugin.reset());
  }

  setFull(enabled: boolean) {
    this.full = enabled;
    document.documentElement.classList.toggle('monitor-immersive', enabled);
    this.display();
  }

  async fullStyle(style: MonitorSettings['style']) {
    try { await this.monitor.save({ ...this.config, style }); }
    catch { this.message = this.t.failed; }
  }

  pickPreset(preset: MonitorSettings['preset']) {
    this.draft = { ...this.draft, ...(preset === 'custom' ? {} : profiles[preset]), preset };
  }

  async changeLanguage(language: string) {
    try {
      await this.preferences.set('language', language);
      this.variables.language = language;
      this.translate.use(language);
    } catch { this.message = this.t.failed; }
  }

  async save() {
    const d = this.draft;
    const range = (val: number, lo: number, hi: number) => Number.isFinite(val) && val >= lo && val <= hi;
    if (!range(d.warning, 20, 119) || !range(d.alarm, d.warning + 0.1, 120) || !range(d.offset, -60, 60)
      || !range(d.hysteresis, 0, 20) || d.bands.some((value, i) => !range(value, 20, 120) || (i > 0 && value <= d.bands[i - 1]))) {
      this.message = this.t.invalid;
      return;
    }
    try {
      await this.monitor.save({ ...d, bands: [...d.bands] });
      this.message = this.t.saved;
      this.display();
    } catch { this.message = this.t.failed; }
  }

  async loadHistory() {
    if (!this.monitor.native) return;
    try { this.history = (await this.monitor.plugin.sessions()).sessions; }
    catch { this.message = this.t.failed; }
  }

  async open(session: Session) {
    this.message = '';
    this.focus = 0;
    try {
      const { points, events } = await this.monitor.plugin.detail({ id: session.id });
      this.selected = session;
      this.detailPoints = points;
      this.events = events;
    } catch { this.message = this.t.failed; }
  }

  async loadChart(range: {from: number; to: number}) {
    const selected = this.selected;
    if (!selected) return;
    const request = ++this.detailRequest;
    try {
      const { points } = await this.monitor.plugin.sessionCurve({ id: selected.id, ...range });
      if (request === this.detailRequest && selected === this.selected) this.detailPoints = points;
    } catch { this.message = this.t.failed; }
  }

  async share(type: 'csv' | 'json') {
    if (!this.selected || this.busy) return;
    await this.command(() => this.monitor.share(this.selected!, type));
  }

  async remove() {
    if (!this.selected || !window.confirm(this.t.removeConfirm)) return;
    try {
      await this.monitor.plugin.remove({ id: this.selected.id });
      this.selected = undefined;
      await this.loadHistory();
    } catch { this.message = this.t.failed; }
  }

  seek(time: number, chart: HTMLElement) {
    if (!time) return;
    if (this.mode === 'live' && time < this.viewStart) {
      this.seconds = this.ranges.find(seconds => Date.now() - time < seconds * 1000) ?? 3600;
      void this.refresh(true).then(() => { this.focus = time; });
    } else this.focus = time;
    chart.scrollIntoView({ block: 'nearest', behavior: 'smooth' });
  }

  time(ms: number) {
    const seconds = Math.floor(ms / 1000);
    return [Math.floor(seconds / 3600), Math.floor(seconds / 60) % 60, seconds % 60]
      .slice(seconds >= 3600 ? 0 : 1).map(part => String(part).padStart(2, '0')).join(':');
  }

  shortTime(ms: number) {
    return ms > 0 && ms < 10000 ? `${(ms / 1000).toFixed(2)} ${this.zh ? '秒' : 's'}` : this.time(ms);
  }

  rangeLabel(seconds: number) {
    if (seconds < 60) return `${seconds} ${this.zh ? '秒' : 's'}`;
    if (seconds < 3600) return `${seconds / 60} ${this.zh ? '分钟' : 'min'}`;
    return this.zh ? '1 小时' : '1 h';
  }

  display() {
    const light = this.config.theme === 'light' || (this.config.theme === 'system' && !matchMedia('(prefers-color-scheme: dark)').matches);
    const color = light ? '#f1f7f4' : this.config.theme === 'black' ? '#000000' : '#0e1415';
    const options = {
      immersive: this.full, awake: this.activeView && this.active && this.state.status !== 'paused' && this.config.screenOn,
      brightness: this.config.brightness, lightBars: light,
    };
    const key = JSON.stringify({ ...options, color });
    if (!this.monitor.native || key === this.appliedDisplay) return;
    this.appliedDisplay = key;
    void Promise.all([this.monitor.plugin.display(options), EdgeToEdge.setBackgroundColor({ color })])
      .catch(() => { this.appliedDisplay = ''; });
  }
}
