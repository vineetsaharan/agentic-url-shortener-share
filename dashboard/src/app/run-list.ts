import { DatePipe } from '@angular/common';
import { ChangeDetectionStrategy, Component, DestroyRef, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { FormsModule } from '@angular/forms';
import { Router, RouterLink } from '@angular/router';
import { catchError, of, switchMap, timer } from 'rxjs';
import { ApiService, describeError } from './api.service';
import { runStyle } from './format';
import { MetricsTiles } from './metrics-tiles';
import { Metrics, RunSummary, Scenario } from './models';

const SCENARIOS: { value: Scenario; label: string; help: string }[] = [
  { value: 'greenfield', label: 'Greenfield', help: 'Build the URL shortener from requirements.' },
  { value: 'brownfield', label: 'Brownfield', help: 'Add risk-based step-up sign-in to the existing service.' },
  { value: 'ambiguous', label: 'Ambiguous', help: 'Start from a vague request; the run asks questions, then plans.' },
];

@Component({
  selector: 'app-run-list',
  imports: [DatePipe, FormsModule, RouterLink, MetricsTiles],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <section class="card" aria-labelledby="start-title">
      <h2 id="start-title">Start a run</h2>
      <form (ngSubmit)="start()">
        <label for="scenario">Scenario</label>
        <select id="scenario" name="scenario" [(ngModel)]="scenario">
          @for (option of scenarios; track option.value) {
            <option [value]="option.value">{{ option.label }}</option>
          }
        </select>
        <p class="muted">{{ help() }}</p>
        @if (scenario === 'ambiguous') {
          <label for="request">Request (optional)</label>
          <input
            id="request"
            name="request"
            type="text"
            maxlength="500"
            placeholder="Make login more secure"
            [(ngModel)]="request"
          />
        }
        @if (startError()) {
          <p class="error" role="alert">{{ startError() }}</p>
        }
        <div class="actions">
          <button type="submit" class="primary" [disabled]="starting()">Start run</button>
        </div>
      </form>
    </section>

    @if (metrics(); as m) {
      <section aria-labelledby="metrics-title">
        <h2 id="metrics-title">Reliability across finished runs</h2>
        <app-metrics-tiles [metrics]="m" />
      </section>
    }

    <section aria-labelledby="runs-title">
      <h2 id="runs-title">Runs</h2>
      @if (loadError()) {
        <p class="error" role="alert">{{ loadError() }}</p>
      }
      @if (runs().length === 0) {
        <p class="muted">No runs yet. Start one above.</p>
      } @else {
        <div class="table-scroll">
          <table>
            <caption class="visually-hidden">Runs, newest first</caption>
            <thead>
              <tr>
                <th scope="col">Run</th>
                <th scope="col">Scenario</th>
                <th scope="col">State</th>
                <th scope="col">Started</th>
              </tr>
            </thead>
            <tbody>
              @for (run of runs(); track run.id) {
                <tr>
                  <th scope="row">
                    <a [routerLink]="['/runs', run.id]">{{ run.id }}</a>
                  </th>
                  <td>{{ run.scenario }}</td>
                  <td>
                    <span class="badge" [class]="'badge ' + style(run).css">{{ style(run).symbol }} {{ style(run).label }}</span>
                    @if (run.waitingOnPerson) {
                      <span class="badge waiting">⏸ Needs a person</span>
                    }
                  </td>
                  <td>{{ run.startedAt | date: 'medium' }}</td>
                </tr>
              }
            </tbody>
          </table>
        </div>
      }
    </section>
  `,
})
export class RunListPage {
  private readonly api = inject(ApiService);
  private readonly router = inject(Router);

  protected readonly scenarios = SCENARIOS;
  protected scenario: Scenario = 'brownfield';
  protected request = '';
  protected readonly runs = signal<RunSummary[]>([]);
  protected readonly metrics = signal<Metrics | null>(null);
  protected readonly loadError = signal('');
  protected readonly startError = signal('');
  protected readonly starting = signal(false);

  constructor() {
    timer(0, 3000)
      .pipe(
        switchMap(() =>
          this.api.runs().pipe(
            catchError((e: unknown) => {
              this.loadError.set(describeError(e));
              return of(null);
            }),
          ),
        ),
        takeUntilDestroyed(inject(DestroyRef)),
      )
      .subscribe((list) => {
        if (list) {
          this.loadError.set('');
          this.runs.set(list);
          this.api.metrics().subscribe({ next: (m) => this.metrics.set(m), error: () => undefined });
        }
      });
  }

  protected help(): string {
    return SCENARIOS.find((s) => s.value === this.scenario)?.help ?? '';
  }

  protected style(run: RunSummary) {
    return runStyle(run.state);
  }

  protected start(): void {
    this.starting.set(true);
    this.startError.set('');
    const request = this.scenario === 'ambiguous' && this.request.trim() ? this.request.trim() : undefined;
    this.api.start(this.scenario, request).subscribe({
      next: (run) => {
        this.starting.set(false);
        void this.router.navigate(['/runs', run.id]);
      },
      error: (e: unknown) => {
        this.starting.set(false);
        this.startError.set(describeError(e));
      },
    });
  }
}
