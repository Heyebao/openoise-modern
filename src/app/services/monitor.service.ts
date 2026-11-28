import { Injectable } from '@angular/core';
import { Capacitor, registerPlugin } from '@capacitor/core';
import { Preferences } from '@capacitor/preferences';
import { Directory, Encoding, Filesystem } from '@capacitor/filesystem';
import { Share } from '@capacitor/share';

export interface MonitorSettings {
  preset: 'night' | 'day' | 'quiet' | 'custom';
  warning: number;
  alarm: number;
  delay: number;
  hold: number;
  cooldown: number;
  hysteresis: number;
  release: number;
  offset: number;
  calibrated: boolean;
  vibrate: boolean;
  notifications: boolean;
  screenOn: boolean;
  brightness: number;
  theme: 'system' | 'dark' | 'light' | 'black';
  style: 'digits' | 'traffic' | 'panel';
  gauge: boolean;
  bands: [number, number, number, number];
}

export interface Point {
  time: number;
  end: number;
  peakAt: number;
  peak: number;
  leq: number | null;
}

interface Metrics {
  started: number;
  measured: number;
  over: number;
  count: number;
  max: number | null;
  maxAt: number;
  min: number | null;
  leq: number | null;
  lastEvent: number;
  warning: number;
  alarm: number;
  offset: number;
  calibrated: boolean;
}

export interface MonitorState extends Metrics {
  cleanupPending?: boolean;
  status: 'idle' | 'starting' | 'running' | 'paused' | 'muted' | 'stopping' | 'saving' | 'error';
  current: number | null;
  severity: 0 | 1 | 2;
  message?: string;
  source?: string;
}

export interface Session extends Metrics {
  id: string;
  ended: number;
  interrupted: boolean;
  windowMs: number;
  source: string;
}

export interface NoiseEvent {
  time: number;
  duration: number;
  peak: number;
  severity: number;
}

export const defaults: MonitorSettings = {
  preset: 'night', warning: 50, alarm: 60, delay: 0, hold: 2000, cooldown: 5000,
  hysteresis: 3, release: 350, offset: 0, calibrated: false, vibrate: false,
  notifications: false, screenOn: true, brightness: -1, theme: 'dark', style: 'digits',
  gauge: true, bands: [40, 50, 60, 70],
};

export const idle: MonitorState = {
  status: 'idle', current: null, severity: 0, started: 0, measured: 0, over: 0,
  count: 0, max: null, min: null, leq: null, maxAt: 0, lastEvent: 0,
  warning: defaults.warning, alarm: defaults.alarm, offset: 0, calibrated: false,
};

interface MonitorPlugin {
  start(options: MonitorSettings & { chinese: boolean }): Promise<void>;
  stop(): Promise<void>;
  pause(): Promise<void>;
  resume(): Promise<void>;
  reset(): Promise<void>;
  state(): Promise<MonitorState>;
  sessions(): Promise<{ sessions: Session[] }>;
  detail(options: { id: string }): Promise<{ points: Point[]; events: NoiseEvent[] }>;
  sessionCurve(options: { id: string; from: number; to: number }): Promise<{ points: Point[] }>;
  liveCurve(options: { seconds: number }): Promise<{ points: Point[] }>;
  exportRows(options: { id: string }): Promise<{ points: Point[]; events: NoiseEvent[] }>;
  remove(options: { id: string }): Promise<void>;
  display(options: { immersive: boolean; awake: boolean; brightness: number; lightBars: boolean }): Promise<void>;
  colors(): Promise<{ light?: string; dark?: string }>;
}

const monitor = registerPlugin<MonitorPlugin>('NoiseMonitor');

/**
 * Typed facade over the native monitor. PCM and capture lifetimes stay in Android; this service only
 * transports snapshots, persists display preferences and exports already-aggregated session data.
 */
@Injectable({ providedIn: 'root' })
export class MonitorService {
  readonly native = Capacitor.getPlatform() === 'android';
  readonly plugin = monitor;
  launching = false;
  settings = { ...defaults };
  readonly ready = this.load();

  constructor() {
    if (this.native) void monitor.colors().then(({ light, dark }) => {
      if (light && dark) {
        document.documentElement.style.setProperty('--m-system-accent-light', light);
        document.documentElement.style.setProperty('--m-system-accent-dark', dark);
      }
    }).catch(() => undefined);
  }

  private async load() {
    const { value } = await Preferences.get({ key: 'modernMonitor' });
    if (!value) return;
    try {
      this.settings = { ...defaults, ...JSON.parse(value) };
    } catch {
      this.settings = { ...defaults };
    }
  }

  async save(settings: MonitorSettings) {
    await Preferences.set({ key: 'modernMonitor', value: JSON.stringify(settings) });
    this.settings = settings;
  }

  async state() {
    return this.native ? monitor.state() : idle;
  }

  async share(session: Session, type: 'csv' | 'json') {
    const { points, events } = await monitor.exportRows({ id: session.id });
    let data: string;
    if (type === 'json') {
      data = JSON.stringify({ units: 'dB(A)', bucketMs: 1000, session, points, events }, null, 2);
    } else {
      const date = (time: number) => new Date(time).toISOString();
      const header = [
        ['unit', 'dB(A)'], ['start_utc', date(session.started)], ['end_utc', date(session.ended)],
        ['measured_ms', session.measured], ['LAeq_dBA', session.leq], ['min_window_dBA', session.min],
        ['max_window_dBA', session.max], ['window_ms', session.windowMs], ['bucket_ms', 1000],
        ['warning_dBA', session.warning], ['alarm_dBA', session.alarm], ['offset_dB', session.offset],
        ['calibrated', session.calibrated], ['alarm_count', session.count], ['alarm_ms', session.over],
        ['interrupted', session.interrupted], ['source', session.source],
      ];
      const curve = points.map(p => [date(p.time), date(p.end), p.leq, p.peak, date(p.peakAt)]);
      const timeline = events.map(e => [date(e.time), e.duration, e.peak, e.severity]);
      data = [
        ...header, [], ['bucket_start_utc', 'last_window_end_utc', 'LAeq_dBA', 'max_window_dBA', 'max_window_time_utc'], ...curve,
        [], ['event_start_utc', 'duration_ms', 'max_window_dBA', 'severity'], ...timeline,
      ].map(row => row.join(',')).join('\r\n');
    }
    const path = `openoise-${session.id}.${type}`;
    const file = await Filesystem.writeFile({ path, data, directory: Directory.Cache, encoding: Encoding.UTF8 });
    await Share.share({ title: 'OpeNoise Modern', files: [file.uri] });
  }
}
