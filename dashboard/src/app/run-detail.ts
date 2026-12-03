import { DatePipe } from '@angular/common';
import { ChangeDetectionStrategy, Component, DestroyRef, computed, inject, input, signal } from '@angular/core';
import { takeUntilDestroyed, toObservable } from '@angular/core/rxjs-interop';
import { FormsModule } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { EMPTY, catchError, map, of, switchMap, takeWhile, tap, timer } from 'rxjs';
import { ApiService, describeError } from './api.service';
import { ApprovalCard } from './approval-card';
import { nodeStyle, runStyle } from './format';
import { MetricsTiles } from './metrics-tiles';
import { AuditEntry, RunDetail } from './models';
import { PlanGraph } from './plan-graph';
import { QuestionCard } from './question-card';
import { Timeline } from './timeline';

@Component({
  selector: 'app-run-detail',
  imports: [DatePipe, FormsModule, RouterLink, PlanGraph, ApprovalCard, QuestionCard, MetricsTiles, Timeline],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <p><a routerLink="/">← All runs</a></p>

    @if (loadError()) {
      <p class="error" role="alert">{{ loadError() }}</p>
    }

    @if (detail(); as run) {
      <header class="run-header">
        <h2>{{ run.id }}</h2>
        <span class="badge" [class]="'badge ' + runCss()">{{ runSymbol() }} {{ runLabel() }}</span>
        <span class="muted">{{ run.scenario }} · started {{ run.startedAt | date: 'medium' }}</span>
      </header>
      @if (run.reason) {
        <p class="muted">{{ run.reason }}</p>
      }

      <div aria-live="polite" class="status-line">
        @if (run.waitingOnPerson) {
          <p class="banner">⏸ This run is waiting for a person. Decide below to let it continue.</p>
        }
      </div>

      @for (set of run.questions; track set.nodeId) {
        <app-question-card [runId]="run.id" [set]="set" (answered)="refreshNow()" />
      }
      @for (approval of run.approvals; track approval.nodeId) {
        <app-approval-card [runId]="run.id" [approval]="approval" (decided)="refreshNow()" />
      }

      <section aria-labelledby="plan-title">
        <h3 id="plan-title">Plan ({{ run.nodes.length }} steps)</h3>
        @if (run.nodes.length === 0) {
          <p class="muted">The run is preparing its workspace…</p>
        } @else {
          <app-plan-graph [nodes]="run.nodes" [selected]="selected()" (select)="toggle($event)" />
        }
        @if (selectedNode(); as node) {
          <div class="card" aria-live="polite">
            <h4>{{ node.id }}</h4>
            <p>{{ node.description }}</p>
            <p class="muted">
              State: {{ nodeLabel(node.state) }}. Depends on: {{ node.dependsOn.length ? node.dependsOn.join(', ') : 'nothing (starts the run)' }}.
              @if (node.highImpact) {
                This step changes something sensitive, so a person must approve it.
              }
            </p>
          </div>
        }
      </section>

      @if (!isFinished()) {
        <section aria-labelledby="control-title">
          <h3 id="control-title">Control</h3>
          @if (!confirmingStop()) {
            <button type="button" class="danger" (click)="confirmingStop.set(true)">Safe-stop this run…</button>
          } @else {
            <div class="card">
              <label for="stop-reason">Reason (kept in the audit log)</label>
              <input id="stop-reason" type="text" maxlength="300" [(ngModel)]="stopReason" />
              @if (stopError()) {
                <p class="error" role="alert">{{ stopError() }}</p>
              }
              <div class="actions">
                <button type="button" class="danger" (click)="stop()">Confirm safe-stop</button>
                <button type="button" (click)="confirmingStop.set(false)">Keep running</button>
              </div>
            </div>
          }
        </section>
      }

      @if (run.metrics; as m) {
        <section aria-labelledby="run-metrics-title">
          <h3 id="run-metrics-title">Reliability for this run</h3>
          <app-metrics-tiles [metrics]="m" />
          <p>
            Audit trail: {{ run.auditEntries }} entries, hash chain
            <strong>{{ run.auditChainValid ? 'verified' : 'BROKEN' }}</strong>.
          </p>
        </section>
      }

      <section aria-labelledby="timeline-title">
        <h3 id="timeline-title">
          Audit trail
          @if (selected()) {
            <span class="muted">for {{ selected() }}</span>
            <button type="button" class="link" (click)="selected.set(null)">Show everything</button>
          }
        </h3>
        <app-timeline [entries]="events()" [node]="selected()" />
      </section>

      @if (isFinished() && run.state !== 'ERROR') {
        <section aria-labelledby="report-title">
          <h3 id="report-title">Report</h3>
          @if (report() === null) {
            <button type="button" (click)="loadReport(run.id)">Load the written report</button>
          } @else {
            <pre class="block report">{{ report() }}</pre>
          }
        </section>
      }
    } @else if (!loadError()) {
      <p class="muted">Loading…</p>
    }
  `,
})
export class RunDetailPage {
  /** From the route, e.g. /runs/:id. */
  readonly id = input.required<string>();

  private readonly api = inject(ApiService);

  protected readonly detail = signal<RunDetail | null>(null);
  protected readonly events = signal<AuditEntry[]>([]);
  protected readonly selected = signal<string | null>(null);
  protected readonly report = signal<string | null>(null);
  protected readonly loadError = signal('');
  protected readonly confirmingStop = signal(false);
  protected readonly stopError = signal('');
  protected stopReason = '';

  protected readonly selectedNode = computed(() => this.detail()?.nodes.find((n) => n.id === this.selected()) ?? null);
  protected readonly isFinished = computed(() => this.detail()?.finishedAt != null);
  protected readonly runCss = computed(() => (this.detail() ? runStyle(this.detail()!.state).css : 'idle'));
  protected readonly runSymbol = computed(() => (this.detail() ? runStyle(this.detail()!.state).symbol : ''));
  protected readonly runLabel = computed(() => (this.detail() ? runStyle(this.detail()!.state).label : ''));

  private readonly poke = signal(0);

  constructor() {
    const pokes = toObservable(this.poke); // must be created here: it needs the injection context
    toObservable(this.id)
      .pipe(
        tap(() => {
          this.detail.set(null);
          this.events.set([]);
          this.report.set(null);
          this.selected.set(null);
        }),
        switchMap((id) =>
          pokes.pipe(
            // every poke (a decision was just sent) restarts the one-second poll straight away
            switchMap(() => timer(0, 1000)),
            switchMap(() =>
              this.fetch(id).pipe(
                catchError((e: unknown) => {
                  this.loadError.set(describeError(e));
                  return EMPTY;
                }),
              ),
            ),
            takeWhile((run) => run.finishedAt == null, true),
          ),
        ),
        takeUntilDestroyed(inject(DestroyRef)),
      )
      .subscribe();
  }

  /** Loads the run, then whatever audit entries are newer than the ones already shown. */
  private fetch(id: string) {
    return this.api.run(id).pipe(
      tap((run) => {
        this.loadError.set('');
        this.detail.set(run);
      }),
      switchMap((run) => {
        const last = this.events().length === 0 ? -1 : this.events()[this.events().length - 1].seq;
        return this.api.events(id, last).pipe(
          tap((more) => this.events.update((current) => [...current, ...more])),
          map(() => run),
          catchError(() => of(run)),
        );
      }),
    );
  }

  protected refreshNow(): void {
    this.poke.update((n) => n + 1);
  }

  protected toggle(id: string): void {
    this.selected.update((current) => (current === id ? null : id));
  }

  protected nodeLabel(state: Parameters<typeof nodeStyle>[0]): string {
    return nodeStyle(state).label;
  }

  protected stop(): void {
    this.stopError.set('');
    this.api.stop(this.id(), this.stopReason.trim()).subscribe({
      next: () => {
        this.confirmingStop.set(false);
        this.refreshNow();
      },
      error: (e: unknown) => this.stopError.set(describeError(e)),
    });
  }

  protected loadReport(id: string): void {
    this.api.report(id).subscribe({
      next: (text) => this.report.set(text),
      error: (e: unknown) => this.loadError.set(describeError(e)),
    });
  }
}
