import { ChangeDetectionStrategy, Component, computed, input, output } from '@angular/core';
import { NODE_HEIGHT, NODE_WIDTH, layoutGraph } from './graph-layout';
import { nodeStyle } from './format';
import { NodeView } from './models';

/** The plan as a picture: one box per step, one line per dependency, each box showing its state in words and a symbol. */
@Component({
  selector: 'app-plan-graph',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <div class="graph-scroll" tabindex="0" role="group" aria-label="Workflow plan, scrolls sideways">
      <svg [attr.width]="layout().width" [attr.height]="layout().height" role="list" aria-label="Steps of the plan">
        @for (edge of layout().edges; track edge.from + '>' + edge.to) {
          <path class="edge" [attr.d]="edge.path" aria-hidden="true" />
        }
        @for (placed of layout().nodes; track placed.node.id) {
          <g
            role="listitem"
            class="node"
            [class]="'node ' + style(placed.node).css + (placed.node.id === selected() ? ' selected' : '')"
            [attr.transform]="'translate(' + placed.x + ',' + placed.y + ')'"
          >
            <g
              role="button"
              tabindex="0"
              [attr.aria-pressed]="placed.node.id === selected()"
              [attr.aria-label]="placed.node.id + ': ' + style(placed.node).label + (placed.node.highImpact ? ', high impact' : '')"
              (click)="choose(placed.node.id)"
              (keydown.enter)="choose(placed.node.id)"
              (keydown.space)="choose(placed.node.id); $event.preventDefault()"
            >
              <rect [attr.width]="width" [attr.height]="height" rx="8" />
              <text class="node-name" x="12" y="23">{{ shorten(placed.node.id) }}</text>
              <text class="node-state" x="12" y="43">
                {{ style(placed.node).symbol }} {{ style(placed.node).label }}{{ placed.node.highImpact ? ' · high impact' : '' }}
              </text>
              <title>{{ placed.node.description }}</title>
            </g>
          </g>
        }
      </svg>
    </div>
  `,
})
export class PlanGraph {
  readonly nodes = input.required<NodeView[]>();
  readonly selected = input<string | null>(null);
  readonly select = output<string>();

  protected readonly width = NODE_WIDTH;
  protected readonly height = NODE_HEIGHT;
  protected readonly layout = computed(() => layoutGraph(this.nodes()));

  protected style(node: NodeView) {
    return nodeStyle(node.state);
  }

  protected shorten(id: string): string {
    return id.length > 21 ? id.slice(0, 20) + '…' : id;
  }

  protected choose(id: string): void {
    this.select.emit(id);
  }
}
