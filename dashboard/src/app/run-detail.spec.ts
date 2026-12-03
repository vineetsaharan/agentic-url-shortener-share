import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import axe from 'axe-core';
import { of, throwError } from 'rxjs';
import { HttpErrorResponse } from '@angular/common/http';
import { ApiService } from './api.service';
import { AuditEntry } from './models';
import { RunDetailPage } from './run-detail';
import { approval, metrics, questions, runDetail, waitFor } from './testing';

const entry = (seq: number, type: string, nodeId: string | null = null): AuditEntry => ({
  seq,
  timestamp: '2026-10-25T10:00:0' + seq + 'Z',
  type,
  nodeId,
  actor: 'orchestrator',
  data: {},
  hash: 'h' + seq,
});

describe('RunDetailPage', () => {
  let api: jasmine.SpyObj<ApiService>;

  function create(detail = runDetail()) {
    api.run.and.returnValue(of(detail));
    const fixture = TestBed.createComponent(RunDetailPage);
    fixture.componentRef.setInput('id', detail.id);
    return fixture;
  }

  beforeEach(() => {
    api = jasmine.createSpyObj<ApiService>('ApiService', ['run', 'events', 'decide', 'answer', 'stop', 'report']);
    api.events.and.returnValue(of([entry(0, 'RUN_STARTED'), entry(1, 'NODE_TRANSITION', 'design')]));
    TestBed.configureTestingModule({ providers: [{ provide: ApiService, useValue: api }, provideRouter([])] });
  });

  it('shows the plan with every step in words, not only colour', async () => {
    const fixture = create();
    const text = await waitFor(fixture, () => (fixture.nativeElement as HTMLElement).querySelector('svg')?.textContent, 'the plan');
    expect(text).toContain('intake');
    expect(text).toContain('Done');
    expect(text).toContain('Needs approval');
    expect(text).toContain('high impact');
  });

  it('shows what is waiting for a person and files the decision when asked', async () => {
    api.decide.and.returnValue(of(undefined));
    const fixture = create(runDetail({ waitingOnPerson: true, approvals: [approval] }));
    const root = fixture.nativeElement as HTMLElement;
    await waitFor(fixture, () => root.querySelector('app-approval-card'), 'the approval card');

    expect(root.textContent).toContain('waiting for a person');
    expect(root.textContent).toContain('Nothing is stored until you decide');
    root.querySelector<HTMLTextAreaElement>('textarea')!.value = 'looks right';
    root.querySelector<HTMLTextAreaElement>('textarea')!.dispatchEvent(new Event('input'));
    const approve = Array.from(root.querySelectorAll('button')).find((b) => b.textContent?.trim() === 'Approve')!;
    approve.click();

    expect(api.decide).toHaveBeenCalledWith(runDetail().id, 'design', 'approve', 'looks right');
  });

  it('shows an approval that failed instead of pretending it worked', async () => {
    api.decide.and.returnValue(throwError(() => new HttpErrorResponse({ status: 409, error: { detail: 'Nothing is waiting for approval on design.' } })));
    const fixture = create(runDetail({ waitingOnPerson: true, approvals: [approval] }));
    const root = fixture.nativeElement as HTMLElement;
    await waitFor(fixture, () => root.querySelector('app-approval-card'), 'the approval card');

    Array.from(root.querySelectorAll('button')).find((b) => b.textContent?.trim() === 'Reject')!.click();
    const alert = await waitFor(fixture, () => root.querySelector('[role="alert"]'), 'the error');
    expect(alert.textContent).toContain('Nothing is waiting');
  });

  it('only sends answers once every question has one', async () => {
    api.answer.and.returnValue(of(undefined));
    const fixture = create(runDetail({ waitingOnPerson: true, questions: [questions] }));
    const root = fixture.nativeElement as HTMLElement;
    await waitFor(fixture, () => root.querySelector('app-question-card'), 'the questions');

    const send = () => Array.from(root.querySelectorAll('button')).find((b) => b.textContent?.trim() === 'Send answers')!;
    expect(send().disabled).toBeTrue();

    const text = root.querySelector<HTMLInputElement>('input[type="text"]')!;
    text.value = 'account takeover';
    text.dispatchEvent(new Event('input'));
    fixture.detectChanges();
    expect(send().disabled).toBeTrue();

    root.querySelectorAll<HTMLInputElement>('input[type="radio"]')[1].click();
    fixture.detectChanges();
    expect(send().disabled).toBeFalse();
    send().click();

    expect(api.answer).toHaveBeenCalledWith(runDetail().id, 'clarify', { threat: 'account takeover', friction: 'risky only' });
  });

  it('asks before stopping a run, and files the reason', async () => {
    api.stop.and.returnValue(of(undefined));
    const fixture = create();
    const root = fixture.nativeElement as HTMLElement;
    const open = await waitFor(fixture, () => Array.from(root.querySelectorAll('button')).find((b) => b.textContent?.includes('Safe-stop')), 'stop');
    open.click();
    expect(api.stop).not.toHaveBeenCalled();

    const reason = await waitFor(fixture, () => root.querySelector<HTMLInputElement>('#stop-reason'), 'the reason field');
    reason.value = 'wrong scenario';
    reason.dispatchEvent(new Event('input'));
    Array.from(root.querySelectorAll('button')).find((b) => b.textContent?.includes('Confirm safe-stop'))!.click();
    expect(api.stop).toHaveBeenCalledWith(runDetail().id, 'wrong scenario');
  });

  it('shows a finished run with its figures, a verified chain and a loadable report', async () => {
    api.report.and.returnValue(of('# Run report\nAll good.'));
    const fixture = create(runDetail({ state: 'SUCCEEDED', finishedAt: '2026-10-25T10:05:00Z', auditChainValid: true, metrics }));
    const root = fixture.nativeElement as HTMLElement;
    await waitFor(fixture, () => root.querySelector('app-metrics-tiles'), 'the metrics');

    expect(root.textContent).toContain('Succeeded');
    expect(root.textContent).toContain('verified');
    expect(root.textContent).toContain('Success rate');
    expect(root.textContent).toContain('50%');
    expect(root.textContent).not.toContain('Safe-stop this run');

    Array.from(root.querySelectorAll('button')).find((b) => b.textContent?.includes('Load the written report'))!.click();
    const report = await waitFor(fixture, () => root.querySelector('pre.report'), 'the report');
    expect(report.textContent).toContain('All good.');
  });

  it('narrows the audit trail to a chosen step', async () => {
    const fixture = create();
    const root = fixture.nativeElement as HTMLElement;
    await waitFor(fixture, () => root.querySelectorAll('.timeline li').length === 2, 'two entries');

    const design = root.querySelector<SVGGElement>('g[role="button"][aria-label^="design"]')!;
    design.dispatchEvent(new MouseEvent('click', { bubbles: true }));
    await waitFor(fixture, () => root.querySelectorAll('.timeline li').length === 1, 'one entry');
    expect(root.textContent).toContain('This step changes something sensitive');
  });

  it('keeps polling after a failed refresh instead of going blank', async () => {
    let calls = 0;
    api.run.and.callFake(() => (++calls === 1 ? throwError(() => new HttpErrorResponse({ status: 0 })) : of(runDetail())));
    const fixture = TestBed.createComponent(RunDetailPage);
    fixture.componentRef.setInput('id', runDetail().id);
    const root = fixture.nativeElement as HTMLElement;
    await waitFor(fixture, () => root.querySelector('[role="alert"]'), 'the error');
    await waitFor(fixture, () => root.querySelector('svg'), 'the plan after recovery');
    expect(root.querySelector('[role="alert"]')).toBeNull();
  });

  it('has no detectable accessibility violations while waiting on a person', async () => {
    const fixture = create(runDetail({ waitingOnPerson: true, approvals: [approval], questions: [questions] }));
    const root = fixture.nativeElement as HTMLElement;
    document.body.appendChild(root);
    await waitFor(fixture, () => root.querySelector('app-approval-card') && root.querySelector('svg'), 'the page');
    const results = await axe.run(root);
    root.remove();
    expect(results.violations.map((v) => v.id + ': ' + v.nodes.map((n) => n.html).join(' | '))).toEqual([]);
  });
});
