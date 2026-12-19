import { connection } from "next/server";
import { cookies } from "next/headers";
import { api } from "@/lib/api/client";
import { currentSession } from "@/lib/auth/server";
import { ANSWER_COOKIE, decodeAnswer, filedText, KIND, NOT_YOURS, PENDING, WHY } from "@/lib/myDeclaration";
import { fileMine } from "./actions";

/**
 * Rule: PM-BOOK-009, PM-BOOK-003, PM-SYS-015 — Декларация: a resident files their own declaration for the book, for a
 * unit the API lists as theirs (WEB-110). The unit in the path is never trusted: one the API does not list shows no
 * form. What it is for is all the form asks; the date, the template and whether this person may are the API's, and its
 * answer — the declaration as filed, waiting for the manager to enter it, or why not — is shown in its words.
 * Server-rendered, no client script: the form posts as a plain form.
 */
// Rule: PM-BOOK-009, PM-BOOK-003, PM-SYS-015
export default async function MyDeclaration({ params }: { params: Promise<{ unitId: string }> }) {
  await connection();
  const { unitId } = await params;
  const back = <p><a href="/my">← Начало</a></p>;
  const session = await currentSession();
  const mine = session ? await api.GET("/api/registry/me/units", {}).catch(() => null) : null;
  const row = mine?.data?.find((r) => r.unitId === unitId);
  if (!session || !row) {
    const why = !session ? "Тук не се влиза с профил." : !mine?.data ? "Обектите ви не са налични. Опитайте отново по-късно." : NOT_YOURS;
    return <>{back}<h1>Декларация за книгата</h1><p>{why}</p></>;
  }
  const answer = decodeAnswer((await cookies()).get(ANSWER_COOKIE)?.value, unitId);
  return (
    <>
      {back}
      <h1>Декларация за книгата</h1>
      <p>{`${row.entranceLabel} · ${row.designation}`}</p>
      {answer?.filed && (
        <section className="unit-block" role="status">
          <p className="said">{filedText(answer.filed)}</p>
          <p>{PENDING}</p>
        </section>
      )}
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
