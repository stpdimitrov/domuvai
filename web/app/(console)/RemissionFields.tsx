import { TYPED_ROWS } from "@/lib/remission";

const ROW = { display: "flex", gap: 12, alignItems: "end", flexWrap: "wrap" } as const;

export type BookUnit = { id: string; designation: string };

/**
 * The remission mark a decision may carry (WEB-86), inside a form that closes an item or records a paper decision: the
 * units whose debt the assembly remits, picked from the book's units, each with a ceiling in euros only where one was
 * voted. Where the book's units cannot be read, the refusal is shown in the API's words and a unit's id is typed instead.
 * All optional; the action turns the rows into the mark (`remissionMarkOf`).
 */
// Rule: PM-DEBT-010
export default function RemissionFields({ units, unread, values }: { units: BookUnit[] | null; unread?: string; values?: Record<string, string | undefined> }) {
  const v = values ?? {};
  const marked = Object.entries(v).some(([name, value]) => name.startsWith("remit") && name !== "remitRows" && value);
  const ceiling = (n: number) => (
    <label>
      Гласуван таван, € (ако има)
      <input type="text" name={`remitCeiling.${n}`} inputMode="decimal" defaultValue={v[`remitCeiling.${n}`]} autoComplete="off" placeholder="напр. 80,00" />
    </label>
  );
  return (
    <details className="wide" open={marked}>
      <summary>Опрощаване на дълг — обектите, чийто дълг решението опрощава</summary>
      <div className="as-hint">
        Само ако общото събрание е решило да опрости задължения: опрощаване по решението се записва после от екрана с дълговете,
        само за обектите, посочени тук, и до тавана им, където е гласуван.
      </div>
      {unread && <div className="as-refused" role="alert">{unread}</div>}
      <input type="hidden" name="remitRows" value={units ? units.length : TYPED_ROWS} />
      {units
        ? units.map((u, n) => (
            <div key={u.id} style={ROW}>
              <label className="check">
                <input type="checkbox" name={`remitUnit.${n}`} value={u.id} defaultChecked={v[`remitUnit.${n}`] === u.id} /> {u.designation}
              </label>
              {ceiling(n)}
            </div>
          ))
        : Array.from({ length: TYPED_ROWS }, (_, n) => (
            <div key={n} style={ROW}>
              <label>
                Обект (идентификатор)
                <input type="text" name={`remitUnit.${n}`} defaultValue={v[`remitUnit.${n}`]} autoComplete="off" />
              </label>
              {ceiling(n)}
            </div>
          ))}
    </details>
  );
}
