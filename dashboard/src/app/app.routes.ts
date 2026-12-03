import { Routes } from '@angular/router';
import { RunDetailPage } from './run-detail';
import { RunListPage } from './run-list';

export const routes: Routes = [
  { path: '', component: RunListPage, title: 'Runs · Orchestrator' },
  { path: 'runs/:id', component: RunDetailPage, title: 'Run · Orchestrator' },
  { path: '**', redirectTo: '' },
];
