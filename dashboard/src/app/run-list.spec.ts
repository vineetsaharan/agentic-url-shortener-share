import { TestBed } from '@angular/core/testing';
import { Router, provideRouter } from '@angular/router';
import axe from 'axe-core';
import { of, throwError } from 'rxjs';
import { HttpErrorResponse } from '@angular/common/http';
import { ApiService } from './api.service';
import { RunSummary } from './models';
import { RunListPage } from './run-list';
import { metrics, waitFor } from './testing';

const summary = (id: string, over: Partial<RunSummary> = {}): RunSummary => ({
  id,
  scenario: 'brownfield',
  state: 'RUNNING',
  reason: '',
  startedAt: '2026-10-25T10:00:00Z',
  finishedAt: null,
  waitingOnPerson: false,
  ...over,
});

describe('RunListPage', () => {
  let api: jasmine.SpyObj<ApiService>;

  beforeEach(() => {
    api = jasmine.createSpyObj<ApiService>('ApiService', ['runs', 'metrics', 'start']);
    api.runs.and.returnValue(of([summary('run-a', { waitingOnPerson: true }), summary('run-b', { state: 'SUCCEEDED' })]));
    api.metrics.and.returnValue(of(metrics));
    TestBed.configureTestingModule({ providers: [{ provide: ApiService, useValue: api }, provideRouter([])] });
  });

  it('lists runs with their state in words and flags the ones that need a person', async () => {
    const fixture = TestBed.createComponent(RunListPage);
    const root = fixture.nativeElement as HTMLElement;
    await waitFor(fixture, () => root.querySelectorAll('tbody tr').length === 2, 'two runs');
    expect(root.textContent).toContain('Needs a person');
    expect(root.textContent).toContain('Succeeded');
    expect(root.textContent).toContain('Reliability across finished runs');
  });

  it('starts the chosen scenario and opens the new run', async () => {
    api.start.and.returnValue(of(summary('run-new')));
    const fixture = TestBed.createComponent(RunListPage);
    const router = TestBed.inject(Router);
    spyOn(router, 'navigate').and.resolveTo(true);
    const root = fixture.nativeElement as HTMLElement;
    await waitFor(fixture, () => root.querySelector('form'), 'the form');

    root.querySelector('form')!.dispatchEvent(new Event('submit'));
    expect(api.start).toHaveBeenCalledWith('brownfield', undefined);
    expect(router.navigate).toHaveBeenCalledWith(['/runs', 'run-new']);
  });

  it('shows why a run could not start', async () => {
    api.start.and.returnValue(throwError(() => new HttpErrorResponse({ status: 429, error: { detail: 'Only 2 runs may be active at once.' } })));
    const fixture = TestBed.createComponent(RunListPage);
    const root = fixture.nativeElement as HTMLElement;
    await waitFor(fixture, () => root.querySelector('form'), 'the form');
    root.querySelector('form')!.dispatchEvent(new Event('submit'));
    const alert = await waitFor(fixture, () => root.querySelector('[role="alert"]'), 'the error');
    expect(alert.textContent).toContain('Only 2 runs');
  });

  it('says so when the API cannot be reached', async () => {
    api.runs.and.returnValue(throwError(() => new HttpErrorResponse({ status: 0 })));
    const fixture = TestBed.createComponent(RunListPage);
    const root = fixture.nativeElement as HTMLElement;
    const alert = await waitFor(fixture, () => root.querySelector('[role="alert"]'), 'the error');
    expect(alert.textContent).toContain('cannot be reached');
  });

  it('has no detectable accessibility violations', async () => {
    const fixture = TestBed.createComponent(RunListPage);
    const root = fixture.nativeElement as HTMLElement;
    document.body.appendChild(root);
    await waitFor(fixture, () => root.querySelectorAll('tbody tr').length === 2, 'two runs');
    const results = await axe.run(root);
    root.remove();
    expect(results.violations.map((v) => v.id + ': ' + v.nodes.map((n) => n.html).join(' | '))).toEqual([]);
  });
});
