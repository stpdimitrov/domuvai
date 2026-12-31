import { connection } from "next/server";
import { cookies } from "next/headers";
import { api } from "@/lib/api/client";
import { occupantOnly, occupantRefusal } from "@/lib/occupant";
import { currentSession } from "@/lib/auth/server";
import { unansweredBy } from "@/lib/refusal";
import { ANSWER_COOKIE, decodeAnswer, filedText, KIND, NOT_YOURS, standingLines, WHY } from "@/lib/myDeclaration";
import { fileMine } from "./actions";

/**
 * Rule: PM-BOOK-009, PM-BOOK-003, PM-SYS-015 — Декларация: a resident files their own declaration for the book, for a
 * unit the API lists as theirs (WEB-110). The unit in the path is never trusted: one the API does not list shows no
 * form. What it is for is all the form asks; the date, the template and whether this person may are the API's, and its
 * answer — the declaration as filed and where it stands, or why not — is shown in its words; the unit's declarations
 * are listed as the API reports them (WEB-113).
 * Server-rendered, no client script: the form posts as a plain form.
 */
// Rule: PM-BOOK-009, PM-BOOK-003, PM-SYS-015
export default async function MyDeclaration({ params }: { params: Promise<{ unitId: string }> }) {
  await connection();
  const { unitId } = await params;
  const back = <p><a href="/my">← Начало</a></p>;
  const session = await currentSession();
  const mine = session ? await api.GET("/api/registry/me/units", {}).catch(() => null) : null;
  const row = mine?.data?.find((r) => r.unitId === unitId && (r.titleRole === "OWN" || r.titleRole === "USR"));
  if (!session || !row) {
    const why = !session ? "Тук не се влиза с профил." : !mine?.data ? "Обектите ви не са налични. Опитайте отново по-късно."
      : occupantOnly(mine.data, { unitId }) ? occupantRefusal("декларациите за обекта") : NOT_YOURS;
    return <>{back}<h1>Декларация за книгата</h1><p>{why}</p></>;
  }
  // Rule: PM-BOOK-009 — where the unit's declarations stand is the API's; it serves the list to the manager, the board and
  // the controller (PM-BOOK-006), so anybody else reads its refusal in its words, never an empty list
  const listed = await api
    .GET("/api/registry/entrances/{entranceId}/book/declarations", { params: { path: { entranceId: row.entranceId }, query: { unitId } } })
    .catch(() => null);
  const answer = decodeAnswer((await cookies()).get(ANSWER_COOKIE)?.value, unitId);
  return (
    <>
      {back}
      <h1>Декларация за книгата</h1>
      <p>{`${row.entranceLabel} · ${row.designation}`}</p>
      {answer?.filed && (
        <section className="unit-block" role="status">
          <p className="said">{filedText(answer.filed)}</p>
        </section>
      )}
      <h2>Подадени декларации</h2>
      {listed?.data
        ? (listed.data.length ? <ul>{standingLines(listed.data).map((line) => <li key={line}>{line}</li>)}</ul> : <p>Няма подадена декларация за обекта.</p>)
        : <p>{unansweredBy(listed, "докъде са стигнали декларациите за обекта")}</p>}
      {answer?.refused && <p className="said" role="alert">{answer.refused}</p>}
      <p>{WHY}</p>
      <form action={fileMine}>
        <input type="hidden" name="unit" value={unitId} />
        <fieldset>
          <legend>За какво е декларацията</legend>
          {Object.entries(KIND).map(([value, label]) => (
            <label key={value}><input type="radio" name="kind" value={value} required />{label}</label>
          ))}
        </fieldset>
        <button type="submit">Подай декларацията</button>
      </form>
    </>
  );
}
