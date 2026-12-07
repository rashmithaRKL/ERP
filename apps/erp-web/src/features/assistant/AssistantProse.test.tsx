import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it } from 'vitest';
import { AssistantProse } from './AssistantProse';

describe('assistant reply formatting', () => {
  it('renders paragraphs, headings, bullets, steps, and emphasis', () => {
    const html = renderToStaticMarkup(
      <AssistantProse
        text={
          'First paragraph.\n\n## Find your lot\n- Use **Inventory**\n- Try `SKU-42`\n\n2. Confirm stock\n3) Open the record'
        }
      />,
    );
    expect(html).toContain('<p>First paragraph.</p><h4>Find your lot</h4>');
    expect(html).toContain(
      '<ul><li>Use <strong>Inventory</strong></li><li>Try <code>SKU-42</code></li></ul>',
    );
    expect(html).toContain('<ol start="2"><li>Confirm stock</li><li>Open the record</li></ol>');
  });

  it('keeps HTML and model-provided links as literal text', () => {
    const html = renderToStaticMarkup(
      <AssistantProse text={'<img src="https://example.test/track" />\n[Open](https://example.test)'} />,
    );
    expect(html).toContain('&lt;img');
    expect(html).toContain('[Open](https://example.test)');
    expect(html).not.toContain('<img');
    expect(html).not.toContain('<a ');
  });
});
