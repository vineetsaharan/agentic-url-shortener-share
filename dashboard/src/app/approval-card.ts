import { ChangeDetectionStrategy, Component, inject, input, output, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { ApiService, describeError } from './api.service';
import { Approval } from './models';

/**
 * One request for a person's decision. It shows exactly what the step proposes (and, for a plan extension, which steps
 * would be added) before the person chooses. The decision is filed under the signed-in reviewer by the API.
 */
@Component({
  selector: 'app-approval-card',
  imports: [FormsModule],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <section class="card attention" [attr.aria-labelledby]="'approval-' + approval().nodeId">
      <h3 [id]="'approval-' + approval().nodeId">Approval needed: {{ approval().nodeId }}</h3>
      <p class="muted">Proposed by {{ approval().requestedBy }}. Nothing is stored until you decide.</p>

      @if (approval().planSummary) {
        <h4>This would add steps to the plan</h4>
        <pre class="block">{{ approval().planSummary }}</pre>
      }

      <h4>Proposed outputs ({{ approval().proposed.length }})</h4>
      @for (item of approval().proposed; track item.name) {
        <details>
          <summary>{{ item.name }}</summary>
          <pre class="block">{{ item.content }}</pre>
        </details>
      }

      <label [for]="'comment-' + approval().nodeId">Comment (kept in the audit log)</label>
      <textarea [id]="'comment-' + approval().nodeId" rows="2" maxlength="1000" [(ngModel)]="comment"></textarea>

      @if (error()) {
        <p class="error" role="alert">{{ error() }}</p>
      }
      <div class="actions">
        <button type="button" class="primary" [disabled]="busy()" (click)="decide('approve')">Approve</button>
        <button type="button" class="danger" [disabled]="busy()" (click)="decide('reject')">Reject</button>
      </div>
    </section>
  `,
})
export class ApprovalCard {
  readonly runId = input.required<string>();
  readonly approval = input.required<Approval>();
  readonly decided = output<void>();

  private readonly api = inject(ApiService);
  protected comment = '';
  protected readonly busy = signal(false);
  protected readonly error = signal('');

  protected decide(decision: 'approve' | 'reject'): void {
    this.busy.set(true);
    this.error.set('');
    this.api.decide(this.runId(), this.approval().nodeId, decision, this.comment).subscribe({
      next: () => {
        this.busy.set(false);
        this.decided.emit();
      },
      error: (e: unknown) => {
        this.busy.set(false);
        this.error.set(describeError(e));
      },
    });
  }
}
