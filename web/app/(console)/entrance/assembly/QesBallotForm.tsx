"use client";

import { useActionState, useState } from "react";
import { checkLine, offersRecord, tooBig } from "@/lib/qesBallot";
import { checkBallot, recordQesBallot, type CheckState, type QesRecordState } from "./qesActions";

/**
 * An absent owner's ballot signed with a qualified electronic signature (WEB-164): download the ballot document for the
 * owner and choice, upload it signed, see the certificate's name and the API's verdicts, tick that the name is the
 * owner's, record. The download is a plain GET; both acts work without a script, so the record's answer is kept here,
 * outside the checked block.
 */
// Rule: PM-GA-017
// Rule: PM-GA-018
// Rule: PM-SYS-014
export default function QesBallotForm({ entrance, assembly, item, parties }: { entrance: string; assembly: string; item: string; parties: string }) {
  const [check, checkAct, checking] = useActionState<CheckState, FormData>(checkBallot, {});
  const [record, recordAct, recording] = useActionState<QesRecordState, FormData>(recordQesBallot, {});
  const v = check.values ?? {};
  const checked = check.checked;
  const view = checked?.view;
  const [stale, setStale] = useState<string>();          // the check the form was changed after: it is no longer offered
  const [oversize, setOversize] = useState<string>();
  const mine = !checked || record.checkId === checked.checkId;   // an earlier check's answer is not said of this one
  const where = (
    <>
      <input type="hidden" name="entrance" value={entrance} />
      <input type="hidden" name="assembly" value={assembly} />
      <input type="hidden" name="item" value={item} />
    </>
  );
  return (
    <>
      <div className="as-note">Бюлетина с квалифициран електронен подпис: изтеглете я, дайте я за подпис и прикачете подписания файл.</div>
      <form action="/entrance/assembly/ballot-document" method="get" className="as-form">
        {where}
        <label>
          Отсъстващ собственик
          <input type="text" name="ownerPartyId" list={parties} required placeholder="идентификатор на собственика" maxLength={36} />
        </label>
        <label>
          Глас
          <select name="choice" defaultValue="FOR">
            <option value="FOR">за</option>
            <option value="AGAINST">против</option>
            <option value="ABSTAIN">въздържал се</option>
          </select>
        </label>
        <div className="wide"><button type="submit" className="chip">Изтегли бюлетината за подпис</button></div>
      </form>
      <form action={checkAct} key={JSON.stringify(v)} className="as-form" onChange={() => setStale(checked?.checkId)}>
        {where}
        <label>
          Отсъстващ собственик
          <input type="text" name="ownerPartyId" list={parties} defaultValue={v.ownerPartyId} required placeholder="идентификатор на собственика" maxLength={36} />
        </label>
        <label>
          Глас в подписаната бюлетина
          <select name="choice" defaultValue={v.choice ?? "FOR"}>
            <option value="FOR">за</option>
            <option value="AGAINST">против</option>
            <option value="ABSTAIN">въздържал се</option>
          </select>
        </label>
        <label>
          Декларация — номер
          <input type="text" name="documentRef" defaultValue={v.documentRef} required maxLength={200} placeholder="входящ номер" />
        </label>
        <label>
          Получена на
          <input type="date" name="receivedOn" defaultValue={v.receivedOn} required />
        </label>
        <label className="wide">
          Подписан файл
          <input type="file" name="signed" required accept=".p7s,.p7m,.pdf,.xml,.asice,.sce" onChange={(e) => {
            const file = e.currentTarget.files?.[0];
            const over = file ? tooBig(file.size) : undefined;
            e.currentTarget.setCustomValidity(over ?? "");   // an oversize file is never sent
            setOversize(over);
          }} />
          <span className="as-hint">До 10 MB.</span>
        </label>
        {oversize && <div className="as-refused" role="alert">{oversize}</div>}
        {check.refused && <div className="as-refused" role="alert">{check.refused}</div>}
        <div className="wide">
          <button type="submit" className="chip" disabled={checking}>{checking ? "Проверява се…" : "Провери подписа"}</button>
          <span className="as-hint">Проверката не вписва нищо.</span>
        </div>
      </form>
      {checked && view && !checking && checked.checkId !== stale && !(mine && record.entered) && (
        <form action={recordAct} key={checked.checkId} className="as-form">
          {where}
          {Object.entries({ ownerPartyId: v.ownerPartyId, choice: v.choice, documentRef: v.documentRef, receivedOn: v.receivedOn,
            documentSha256: checked.sha256, signature: checked.signature, checkId: checked.checkId,
            key: (mine && record.key) || checked.key }).map(([name, value]) => <input key={name} type="hidden" name={name} value={value} />)}
          <div className="wide">
            <div><span className="k">Име в удостоверението</span> <strong>{view.signerName}</strong></div>
            <div><span className="k">Собственик по книгата</span> {checked.owner ?? <>името не е прочетено · <span className="mono">{v.ownerPartyId}</span></>}</div>
            <div><span className="k">Проверил</span> {view.provider} · подписано {view.signedAt}</div>
            <ul>{view.checks.map((c) => <li key={c.check}>{checkLine(c)}</li>)}</ul>
          </div>
          {offersRecord({ acceptable: view.acceptable, checkId: checked.checkId }, stale, mine && !!record.entered) ? (
            <>
              <label className="wide">
                <input type="checkbox" name="nameMatch" value={checked.checkId} required /> Името в удостоверението е на собственика
              </label>
              <div className="wide">
                <button type="submit" className="chip active" disabled={recording}>{recording ? "Вписва се…" : "Впиши бюлетината с КЕП"}</button>
              </div>
            </>
          ) : <div className="as-refused" role="alert">Подписът не отговаря на изискванията — бюлетината не може да бъде вписана с него.</div>}
        </form>
      )}
      {mine && record.refused && <div className="as-refused" role="alert">{record.refused}</div>}
      {mine && record.entered && <div className="as-note" role="status">Бюлетината с КЕП е вписана.</div>}
    </>
  );
}
