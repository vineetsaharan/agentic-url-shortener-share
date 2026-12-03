import { NODE_HEIGHT, NODE_WIDTH, layoutGraph } from './graph-layout';
import { node } from './testing';

describe('layoutGraph', () => {
  it('puts a node one column right of its deepest dependency', () => {
    const layout = layoutGraph([node('a'), node('b', ['a']), node('c', ['b']), node('d', ['a', 'c'])]);
    const layerOf = (id: string) => layout.nodes.find((n) => n.node.id === id)!.layer;
    expect(layerOf('a')).toBe(0);
    expect(layerOf('b')).toBe(1);
    expect(layerOf('c')).toBe(2);
    expect(layerOf('d')).toBe(3);
  });

  it('stacks parallel branches in the same column without overlap', () => {
    const layout = layoutGraph([node('root'), node('left', ['root']), node('right', ['root']), node('join', ['left', 'right'])]);
    const left = layout.nodes.find((n) => n.node.id === 'left')!;
    const right = layout.nodes.find((n) => n.node.id === 'right')!;
    expect(left.layer).toBe(right.layer);
    expect(left.x).toBe(right.x);
    expect(Math.abs(left.y - right.y)).toBeGreaterThanOrEqual(NODE_HEIGHT);
  });

  it('draws one edge per dependency, running left to right', () => {
    const layout = layoutGraph([node('a'), node('b', ['a']), node('c', ['a', 'b'])]);
    expect(layout.edges.map((e) => e.from + '>' + e.to).sort()).toEqual(['a>b', 'a>c', 'b>c']);
    const first = layout.edges.find((e) => e.from === 'a' && e.to === 'b')!;
    expect(first.path.startsWith('M' + (12 + NODE_WIDTH))).toBeTrue();
  });

  it('sizes the canvas to fit every node', () => {
    const layout = layoutGraph([node('a'), node('b', ['a']), node('c', ['a'])]);
    for (const placed of layout.nodes) {
      expect(placed.x + NODE_WIDTH).toBeLessThanOrEqual(layout.width);
      expect(placed.y + NODE_HEIGHT).toBeLessThanOrEqual(layout.height);
    }
  });

  it('copes with an empty plan, a dependency that is not in the plan, and a cycle', () => {
    expect(layoutGraph([]).nodes).toEqual([]);
    expect(layoutGraph([node('a', ['ghost'])]).edges).toEqual([]);
    const cyclic = layoutGraph([node('a', ['b']), node('b', ['a'])]);
    expect(cyclic.nodes.length).toBe(2);
  });

  it('is deterministic for the same plan', () => {
    const plan = [node('a'), node('b', ['a']), node('c', ['a'])];
    expect(layoutGraph(plan)).toEqual(layoutGraph(plan));
  });
});
