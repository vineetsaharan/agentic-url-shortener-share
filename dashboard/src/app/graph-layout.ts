import { NodeView } from './models';

export const NODE_WIDTH = 176;
export const NODE_HEIGHT = 56;
const GAP_X = 72;
const GAP_Y = 20;
const PADDING = 12;

export interface PlacedNode {
  node: NodeView;
  layer: number;
  x: number;
  y: number;
}

export interface PlacedEdge {
  from: string;
  to: string;
  path: string;
}

export interface GraphLayout {
  nodes: PlacedNode[];
  edges: PlacedEdge[];
  width: number;
  height: number;
}

/**
 * Lays the plan out in columns: a node sits one column right of its deepest dependency, so every edge points
 * forward and parallel branches line up under each other. Deterministic, so the picture does not shuffle between refreshes.
 */
export function layoutGraph(nodes: NodeView[]): GraphLayout {
  const byId = new Map(nodes.map((n) => [n.id, n]));
  const depth = new Map<string, number>();

  const depthOf = (id: string, trail: Set<string>): number => {
    const known = depth.get(id);
    if (known !== undefined) {
      return known;
    }
    if (trail.has(id)) {
      return 0; // a cycle cannot occur in a valid plan; do not recurse forever if the API ever sent one
    }
    trail.add(id);
    const node = byId.get(id);
    const parents = (node?.dependsOn ?? []).filter((d) => byId.has(d));
    const value = parents.length === 0 ? 0 : 1 + Math.max(...parents.map((p) => depthOf(p, trail)));
    trail.delete(id);
    depth.set(id, value);
    return value;
  };

  const rows = new Map<number, number>();
  const placed: PlacedNode[] = nodes.map((node) => {
    const layer = depthOf(node.id, new Set());
    const row = rows.get(layer) ?? 0;
    rows.set(layer, row + 1);
    return {
      node,
      layer,
      x: PADDING + layer * (NODE_WIDTH + GAP_X),
      y: PADDING + row * (NODE_HEIGHT + GAP_Y),
    };
  });

  const position = new Map(placed.map((p) => [p.node.id, p]));
  const edges: PlacedEdge[] = [];
  for (const target of placed) {
    for (const dependency of target.node.dependsOn) {
      const source = position.get(dependency);
      if (!source) {
        continue;
      }
      const x1 = source.x + NODE_WIDTH;
      const y1 = source.y + NODE_HEIGHT / 2;
      const x2 = target.x;
      const y2 = target.y + NODE_HEIGHT / 2;
      const bend = (x2 - x1) / 2;
      edges.push({
        from: dependency,
        to: target.node.id,
        path: `M${x1},${y1} C${x1 + bend},${y1} ${x2 - bend},${y2} ${x2},${y2}`,
      });
    }
  }

  const layers = placed.length === 0 ? 0 : Math.max(...placed.map((p) => p.layer)) + 1;
  const tallest = rows.size === 0 ? 0 : Math.max(...rows.values());
  return {
    nodes: placed,
    edges,
    width: PADDING * 2 + layers * NODE_WIDTH + Math.max(0, layers - 1) * GAP_X,
    height: PADDING * 2 + tallest * NODE_HEIGHT + Math.max(0, tallest - 1) * GAP_Y,
  };
}
