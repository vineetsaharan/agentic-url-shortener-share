import { ChangeDetectionStrategy, Component, computed, inject, input, output, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { ApiService, describeError } from './api.service';
import { QuestionSet } from './models';

/** Questions a step is waiting on. Every one needs an answer; a choice accepts only one of its options. */
@Component({
  selector: 'app-question-card',
  imports: [FormsModule],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <section class="card attention" [attr.aria-labelledby]="'questions-' + set().nodeId">
      <h3 [id]="'questions-' + set().nodeId">Questions from {{ set().nodeId }}</h3>
      <p class="muted">Asked by {{ set().askedBy }}. Your answers decide how the plan continues.</p>

      @for (question of set().questions; track question.id) {
        @if (question.options.length > 0) {
          <fieldset>
            <legend>{{ question.text }}</legend>
            @if (question.context) {
              <p class="muted" [id]="'ctx-' + set().nodeId + '-' + question.id">{{ question.context }}</p>
            }
            @for (option of question.options; track option) {
              <label class="choice">
                <input
                  type="radio"
                  [name]="set().nodeId + '-' + question.id"
                  [value]="option"
                  [checked]="answers()[question.id] === option"
                  (change)="setAnswer(question.id, option)"
                />
                {{ option }}
              </label>
            }
          </fieldset>
        } @else {
          <label [for]="'q-' + set().nodeId + '-' + question.id">{{ question.text }}</label>
          @if (question.context) {
            <p class="muted">{{ question.context }}</p>
          }
          <input
            type="text"
            maxlength="500"
            [id]="'q-' + set().nodeId + '-' + question.id"
            [value]="answers()[question.id] ?? ''"
            (input)="setAnswer(question.id, $any($event.target).value)"
          />
        }
      }

      @if (error()) {
        <p class="error" role="alert">{{ error() }}</p>
      }
      <div class="actions">
        <button type="button" class="primary" [disabled]="busy() || !complete()" (click)="send()">Send answers</button>
      </div>
    </section>
  `,
})
export class QuestionCard {
  readonly runId = input.required<string>();
  readonly set = input.required<QuestionSet>();
  readonly answered = output<void>();

  private readonly api = inject(ApiService);
  protected readonly answers = signal<Record<string, string>>({});
  protected readonly busy = signal(false);
  protected readonly error = signal('');
  protected readonly complete = computed(() =>
    this.set().questions.every((q) => (this.answers()[q.id] ?? '').trim().length > 0),
  );

  protected setAnswer(id: string, value: string): void {
    this.answers.update((current) => ({ ...current, [id]: value }));
  }

  protected send(): void {
    this.busy.set(true);
    this.error.set('');
    this.api.answer(this.runId(), this.set().nodeId, this.answers()).subscribe({
      next: () => {
        this.busy.set(false);
        this.answered.emit();
      },
      error: (e: unknown) => {
        this.busy.set(false);
        this.error.set(describeError(e));
      },
    });
  }
}
