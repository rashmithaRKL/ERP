type Block = { kind: 'paragraph' | 'heading' | 'ordered' | 'bullets'; lines: string[]; start?: number };

/** Render common reply formatting as text and semantic elements. Links come from ERP sources. */
export function AssistantProse({ text }: { text: string }) {
  const blocks: Block[] = [];
  let current: Block | undefined;

  for (const raw of text.split(/\r?\n/)) {
    const line = raw.trim();
    if (!line) {
      current = undefined;
      continue;
    }
    const heading = /^#{1,6}\s+(.+)$/.exec(line);
    if (heading) {
      blocks.push({ kind: 'heading', lines: [heading[1]] });
      current = undefined;
      continue;
    }
    const item = /^(?:(\d{1,3})[.)]|[-*•])\s+(.+)$/.exec(line);
    const kind = item ? (item[1] ? 'ordered' : 'bullets') : 'paragraph';
    if (current?.kind !== kind) {
      current = { kind, lines: [], start: item?.[1] ? Number(item[1]) : undefined };
      blocks.push(current);
    }
    current.lines.push(item?.[2] ?? line);
  }

  return (
    <div className="assistant-prose">
      {blocks.map(({ kind, lines, start }, index) => {
        if (kind === 'heading') return <h4 key={index}>{emphasis(lines[0])}</h4>;
        if (kind === 'paragraph') return <p key={index}>{emphasis(lines.join(' '))}</p>;
        const List = kind === 'ordered' ? 'ol' : 'ul';
        return (
          <List key={index} start={start}>
            {lines.map((line, itemIndex) => (
              <li key={itemIndex}>{emphasis(line)}</li>
            ))}
          </List>
        );
      })}
    </div>
  );
}

function emphasis(line: string) {
  return line.split(/(\*\*[^*]+\*\*|`[^`]+`)/).map((part, index) => {
    if (index % 2 === 0) return part;
    return part.startsWith('**') ? (
      <strong key={index}>{part.slice(2, -2)}</strong>
    ) : (
      <code key={index}>{part.slice(1, -1)}</code>
    );
  });
}
