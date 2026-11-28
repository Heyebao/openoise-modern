import { Routes } from '@angular/router';
import { TabsPage } from './tabs.page';

export const routes: Routes = [
  {
    path: 'pages/tabs',
    component: TabsPage,
    children: [
      {
        path: 'monitor', data: { mode: 'live' },
        loadComponent: () => import('../monitor/monitor.page').then(m => m.MonitorPage),
      },
      {
        path: 'history', data: { mode: 'history' },
        loadComponent: () => import('../monitor/monitor.page').then(m => m.MonitorPage),
      },
      {
        path: 'monitor-settings', data: { mode: 'settings' },
        loadComponent: () => import('../monitor/monitor.page').then(m => m.MonitorPage),
      },
      {
        path: 'noisemeter',
        loadComponent: () =>
          import('../noisemeter/noisemeter.page').then((m) => m.NoisemeterPage),
      },
      {
        path: 'settings',
        loadComponent: () =>
          import('../settings/settings.page').then((m) => m.SettingsPage),
      },
      {
        path: 'info',
        loadComponent: () =>
          import('../info/info.page').then((m) => m.InfoPage),
      },
      {
        path: 'saveddata',
        loadComponent: () =>
          import('../savedata/savedata.page').then((m) => m.SavedataPage),
      },
      {
        path: '',
        redirectTo: '/pages/tabs/monitor',
        pathMatch: 'full',
      },
    ],
  },
  {
    path: '',
    redirectTo: '/pages/tabs/monitor',
    pathMatch: 'full',
  },
];
