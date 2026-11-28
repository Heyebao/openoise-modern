import { Component, ElementRef, EventEmitter, Input, OnChanges, Output, SimpleChanges, ViewChild } from '@angular/core';
import { DatePipe, DecimalPipe } from '@angular/common';
import { Point } from '../../services/monitor.service';
import { english } from './monitor-text';

@Component({
  selector: 'sound-chart',
  imports: [DatePipe, DecimalPipe],
  template: `
    <div class="chart-body">
      <div class="levels" aria-hidden="true">
        @for (tick of ticks; track tick) {
          <span [style.top.%]="y(tick) * 100 / 160">{{tick}}</span>
        }
      </div>
      <svg #plot viewBox="26 0 574 160" preserveAspectRatio="none" role="img" [attr.aria-label]="t.curveDetail"
           (pointerdown)="pointerDown($event)" (pointermove)="pointerMove($event)" (pointerup)="pointerUp()"
           (pointercancel)="pointerStart = null">
        @for (tick of ticks; track tick) {
          <line x1="32" x2="590" [attr.y1]="y(tick)" [attr.y2]="y(tick)" class="grid" />
        }
        <line x1="32" x2="590" [attr.y1]="y(alarm)" [attr.y2]="y(alarm)" class="threshold" />
        <path [attr.d]="path" class="trace" />
        <path [attr.d]="overPath" class="over" />
        @if (peak) { <circle [attr.cx]="x(pointTime(peak))" [attr.cy]="y(peak.peak)" r="3.8" class="peak" /> }
        @if (selected; as point) {
          <line [attr.x1]="x(pointTime(point))" [attr.x2]="x(pointTime(point))" y1="9" y2="150" class="cursor" />
          <circle [attr.cx]="x(pointTime(point))" [attr.cy]="y(point.peak)" r="5" class="peak" />
        }
      </svg>
    </div>
    <div class="axis">
      <span>{{begin | date:'HH:mm:ss'}}</span>
      <span class="reading" aria-live="polite">@if (selected; as point) {
        {{point.peakAt | date:'HH:mm:ss'}} · {{point.peak | number:'1.1-1'}} dB(A)
      } @else if (!points.length) { {{t.emptyCurve}} }</span>
      <span>{{finish | date:'HH:mm:ss'}}</span>
    </div>
    @if (interactive && points.length > 1) {
      <div class="controls">
        <button type="button" [disabled]="windowMs >= duration" (click)="zoom(0.5)">{{t.zoomOut}}</button>
        <button type="button" [disabled]="windowMs <= minimumRange" (click)="zoom(2)">{{t.zoomIn}}</button>
        <button type="button" [disabled]="begin <= start" (click)="pan(-windowMs / 3)">{{t.older}}</button>
        <button type="button" [disabled]="finish >= end" (click)="pan(windowMs / 3)">{{t.newer}}</button>
      </div>
    }
  `,
  styles: `
    :host { display: block; }
    .chart-body { display: grid; grid-template-columns: max-content minmax(0, 1fr); gap: .4rem; }
    .levels {
      display: grid;
      justify-items: end;
      min-inline-size: 4ch;
      color: var(--m-muted);
      font-size: .75rem;
      font-variant-numeric: tabular-nums;
      line-height: 1;
    }
    /* Share one grid cell so labels determine the gutter width without changing plot height. */
    .levels span {
      grid-area: 1 / 1;
      align-self: start;
      position: relative;
      transform: translateY(-50%);
      white-space: nowrap;
    }
    svg { display: block; width: 100%; height: 147px; touch-action: pan-y; }
    line, path { vector-effect: non-scaling-stroke; }
    .grid { stroke: var(--m-line); }
    .threshold { stroke: var(--m-alarm); stroke-dasharray: 5 5; opacity: .8; }
    .trace, .over { fill: none; stroke: var(--m-accent); stroke-width: 2; }
    .over { stroke: var(--m-alarm); stroke-width: 2.6; }
    .peak { fill: var(--m-accent); stroke: var(--m-card); stroke-width: 1; }
    .cursor { stroke: var(--m-muted); stroke-dasharray: 3 4; }
    .axis, .controls { display: flex; justify-content: space-between; gap: .4rem; }
    .axis { min-height: 17px; color: var(--m-muted); font-size: .7rem; font-variant-numeric: tabular-nums; }
    .reading { text-align: center; }
    .controls { justify-content: center; flex-wrap: wrap; margin-top: 8px; }
    button { color: var(--m-accent); background: var(--m-surface); border-radius: 14px; min-height: 34px; padding: 4px 12px; }
    button:disabled { opacity: .45; }
  `,
})
export class SoundChart implements OnChanges {
  @Input() points: Point[] = [];
  @Input() start = 0;
  @Input() end = 1;
  @Input() alarm = 60;
  @Input() focus = 0;
  @Input() interactive = true;
  @Input() t = english;
  @Output() viewChanged = new EventEmitter<{from: number; to: number}>();
  @ViewChild('plot') plot?: ElementRef<SVGSVGElement>;
  selected?: Point;
  peak?: Point;
  ticks: number[] = [];
  path = '';
  overPath = '';
  pointerStart: { x: number; begin: number } | null = null;
  begin = 0;
  finish = 1;
  private floor = 20;
  private ceiling = 100;
  private visible: Point[] = [];
  private selectionTime = 0;

  get duration() { return Math.max(1, this.end - this.start); }
  get minimumRange() { return Math.min(5000, this.duration); }
  get windowMs() { return this.finish - this.begin; }

  ngOnChanges(changes: SimpleChanges) {
    const full = this.windowMs >= Math.max(1, (changes['end']?.previousValue ?? this.end) - (changes['start']?.previousValue ?? this.start));
    if (full || changes['start']?.firstChange) this.setWindow(this.start, this.duration);
    else if (changes['start'] || changes['end']) this.setWindow(this.begin, this.windowMs);
    if (changes['focus'] && this.focus) {
      if (this.focus < this.begin || this.focus > this.finish) {
        this.setWindow(this.focus - this.windowMs / 2, this.windowMs);
        this.publishView();
      }
      this.selectionTime = this.focus;
      this.selected = this.nearest(this.focus);
    }
    if (changes['points'] && this.selectionTime) this.selected = this.nearest(this.selectionTime);
    this.redraw();
  }

  x(time: number) { return 32 + (time - this.begin) * 558 / this.windowMs; }
  y(level: number) { return 150 - 140 * (level - this.floor) / (this.ceiling - this.floor); }

  zoom(factor: number) {
    const range = Math.max(this.minimumRange, Math.min(this.duration, this.windowMs / factor));
    const center = this.selected?.peakAt ?? (this.begin + this.finish) / 2;
    this.setWindow(center - range / 2, range);
    this.redraw();
    this.publishView();
  }

  pan(delta: number) {
    this.setWindow(this.begin + delta, this.windowMs);
    this.redraw();
    this.publishView();
  }

  pointerDown(event: PointerEvent) {
    if (!this.interactive || !this.plot) return;
    this.selectionTime = this.pointerTime(event);
    this.selected = this.nearest(this.selectionTime);
    this.pointerStart = { x: event.clientX, begin: this.begin };
    this.plot?.nativeElement.setPointerCapture(event.pointerId);
  }

  pointerMove(event: PointerEvent) {
    if (!this.pointerStart || !this.plot || this.windowMs >= this.duration) return;
    const delta = this.pointerStart.x - event.clientX;
    if (Math.abs(delta) < 5) return;
    this.setWindow(this.pointerStart.begin + delta * this.windowMs / this.plot.nativeElement.clientWidth, this.windowMs);
    this.selected = undefined;
    this.selectionTime = 0;
    this.redraw();
  }

  pointerUp() {
    if (this.pointerStart && Math.abs(this.begin - this.pointerStart.begin) > 0) this.publishView();
    this.pointerStart = null;
  }

  pointTime(point: Point) { return Math.min(this.finish, Math.max(this.begin, point.peakAt)); }

  private publishView() { this.viewChanged.emit({ from: Math.floor(this.begin), to: Math.ceil(this.finish) }); }

  private pointerTime(event: PointerEvent) {
    const plot = this.plot!.nativeElement;
    const { x, width } = plot.viewBox.baseVal;
    const rect = plot.getBoundingClientRect();
    const plotX = x + (event.clientX - rect.left) * width / rect.width;
    return this.begin + (plotX - 32) * this.windowMs / 558;
  }

  private setWindow(begin: number, range: number) {
    range = Math.max(1, Math.min(this.duration, range));
    this.begin = Math.max(this.start, Math.min(this.end - range, begin));
    this.finish = this.begin + range;
  }

  private nearest(time: number) {
    return this.points.reduce<Point | undefined>((best, point) =>
      point.end >= this.begin && point.time <= this.finish && (!best || Math.abs(point.peakAt - time) < Math.abs(best.peakAt - time)) ? point : best, undefined);
  }

  private redraw() {
    this.visible = this.points.filter(p => p.end >= this.begin && p.time <= this.finish);
    if (this.selected && (this.selected.end < this.begin || this.selected.time > this.finish)) this.selected = undefined;
    const levels = this.visible.map(p => p.peak);
    this.floor = Math.floor(Math.min(40, this.alarm - 10, ...levels) / 20) * 20;
    this.ceiling = Math.ceil(Math.max(70, this.floor + 40, this.alarm + 5, ...levels) / 20) * 20;
    this.ticks = Array.from({ length: 5 }, (_, i) => this.floor + Math.round((this.ceiling - this.floor) * i / 4));
    this.path = '';
    this.overPath = '';
    this.peak = undefined;
    let previous: Point | undefined;
    const coords = (p: Point) => `${this.x(this.pointTime(p)).toFixed(1)},${this.y(p.peak).toFixed(1)}`;
    for (const point of this.visible) {
      const connected = previous && point.time - previous.end <= 1300;
      this.path += (connected ? 'L' : 'M') + coords(point);
      if (connected && previous && (previous.peak >= this.alarm || point.peak >= this.alarm)) {
        if (previous.peak >= this.alarm && point.peak >= this.alarm) this.overPath += 'M' + coords(previous) + 'L' + coords(point);
        else {
          const fraction = (this.alarm - previous.peak) / (point.peak - previous.peak);
          const edge = `${this.x(this.pointTime(previous) + fraction * (this.pointTime(point) - this.pointTime(previous))).toFixed(1)},${this.y(this.alarm).toFixed(1)}`;
          this.overPath += 'M' + (previous.peak >= this.alarm ? coords(previous) : edge) + 'L' + (point.peak >= this.alarm ? coords(point) : edge);
        }
      }
      if (!this.peak || point.peak > this.peak.peak) this.peak = point;
      previous = point;
    }
  }
}
