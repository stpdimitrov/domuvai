"use client";

import { useActionState } from "react";

/** What a form holds after a submission: the form as typed, the API's words, and — where no redirect follows — what it recorded. */
export type FormState = { refused?: string; input?: Record<string, string>; said?: string };

/** One field; with `options` a select, led by an empty choice. `value` is what it holds before anything is typed. */
export type Field = { name: string; label: string; type?: "date" | "month" | "datetime-local" | "textarea" | "file"; multiple?: boolean; list?: string; value?: string; options?: { value: string; label: string }[] };

/** One act asked of the API from a screen: its fields, its button, the refusal in the API's words. Works without a script. */
export function ActForm({ act, hidden, title, hint, fields = [], button }: {
  act: (state: FormState, form: FormData) => Promise<FormState>;
  hidden: Record<string, string>; title?: string; hint?: string; fields?: Field[]; button: string;
}) {
  const [state, send, pending] = useActionState<FormState, FormData>(act, {});
  const input = state.input ?? {};
  return (
    <form action={send} key={JSON.stringify(state.input ?? null)} className="as-form" style={{ margin: "12px 0" }}>
      {Object.entries(hidden).map(([name, value]) => <input key={name} type="hidden" name={name} value={input[name] ?? value} />)}   {/* an action may renew a hidden value: an Idempotency-Key */}
      {title && <div className="wide acct-title">{title}</div>}
      {hint && <div className="wide as-hint">{hint}</div>}
      {fields.map((f) => (
        <label key={f.name} className="wide">{f.label}
          {f.options ? (
            <select name={f.name} defaultValue={input[f.name] ?? f.value ?? ""}>
              <option value="">— изберете —</option>
              {f.options.map((o) => <option key={o.value} value={o.value}>{o.label}</option>)}
            </select>
          ) : f.type === "textarea" ? <textarea name={f.name} rows={3} defaultValue={input[f.name] ?? f.value} />
            : f.type === "file" ? <input type="file" name={f.name} multiple={f.multiple} accept="application/pdf,image/*" />
            : <input type={f.type ?? "text"} name={f.name} list={f.list} defaultValue={input[f.name] ?? f.value} />}
        </label>
      ))}
      {state.said && <div className="wide" role="status">{state.said}</div>}
      {state.refused && <div className="wide as-refused" role="alert">{state.refused}</div>}
      <div className="wide"><button type="submit" className="chip active" disabled={pending}>{pending ? "Записва се…" : button}</button></div>
    </form>
  );
}
