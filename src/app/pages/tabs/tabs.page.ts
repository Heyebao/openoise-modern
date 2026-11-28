import { Component, inject } from '@angular/core';
import { Router } from '@angular/router';
import { IonTabs, IonTabBar, IonTabButton, IonIcon, IonLabel } from '@ionic/angular/standalone';
import { addIcons } from 'ionicons';
import { pulseOutline, statsChartOutline, settingsOutline, timeOutline } from 'ionicons/icons';
import { MonitorService } from '../../services/monitor.service';
import { VariabiliService } from '../../services/variabili.service';
import { chinese, english } from '../monitor/monitor-text';

@Component({
  selector: 'app-tabs', templateUrl: 'tabs.page.html', styleUrl: 'tabs.page.scss',
  imports: [IonTabs, IonTabBar, IonTabButton, IonIcon, IonLabel],
})
export class TabsPage {
  private readonly variables = inject(VariabiliService);
  private readonly router = inject(Router);
  readonly monitor = inject(MonitorService);
  get t() { return this.variables.language.startsWith('zh') ? chinese : english; }
  get url() { return this.router.url.split('?')[0]; }
  constructor() { addIcons({ pulseOutline, statsChartOutline, settingsOutline, timeOutline }); }
}
