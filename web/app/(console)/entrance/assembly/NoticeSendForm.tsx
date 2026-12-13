"use client";

import { useActionState } from "react";
import { CHANNEL, NOTICE } from "@/lib/noticeHistory";
import { recordNoticeSend, type NoticeSendState } from "./actions";

/**
 * Recording an electronic send of a posted notice (WEB-102): which notice, the channel, when, to how many. Works without
 * a script. The form is offered whatever is posted: a send before its posting act is the API's refusal, shown in its
 * words, the fields kept. [notices]: the notices this record is about — the assembly's or a paper decision's.
 */
// Rule: PM-PMC-018, PM-SYS-007, PM-SYS-014 (the key the action sends)
export default function NoticeSendForm({ entrance, assembly, decision, notices, mintedKey }: {
  entrance: string; assembly?: string; decision?: string; notices: string[]; mintedKey: string;
}) {
  const [state, act, pending] = useActionState<NoticeSendState, FormData>(recordNoticeSend, {});
  const v = state.values ?? {};
  return (
    <form action={act} key={JSON.stringify(state)} className="as-form">
      <input type="hidden" name="entrance" value={entrance} />
      {assembly && <input type="hidden" name="assembly" value={assembly} />}
      {decision && <input type="hidden" name="decision" value={decision} />}
      <input type="hidden" name="key" value={state.key ?? mintedKey} />
      <label>
        Коя покана
        <select name="notice" defaultValue={v.notice ?? notices[0]} required>
          {notices.map((n) => <option key={n} value={n}>{NOTICE[n] ?? n}</option>)}
        </select>
      </label>
      <label>
        Канал
        <select name="channel" defaultValue={v.channel ?? "EMAIL"} required>
          {Object.entries(CHANNEL).map(([code, word]) => <option key={code} value={code}>{word}</option>)}
        </select>
      </label>
      <label>
        Изпратено на (София)
        <input type="datetime-local" step="1" name="sentAt" defaultValue={v.sentAt} required />
      </label>
      <label>
        До колко получатели
        <input type="number" min="0" step="1" name="recipientCount" defaultValue={v.recipientCount} required />
      </label>
      {state.refused && <div className="as-refused" role="alert">{state.refused}</div>}
      {state.sent && <div className="as-hint" role="status">Изпращането е вписано до обявяването.</div>}
      <div className="wide">
        <button type="submit" className="chip active" disabled={pending}>{pending ? "Вписва се…" : "Впиши изпращането"}</button>
        <span className="as-hint">
          Изпращането е доказателство до обявяването, не вместо него: покана се смята за доставена с обявяването ѝ. Дали е обявена
          и дали изпращането е след обявяването — преценява системата. Оттук не се изпраща нищо.
        </span>
      </div>
    </form>
  );
}
