import { connection } from "next/server";
import { cookies } from "next/headers";
import { api } from "@/lib/api/client";
import { occupantOnly, occupantRefusal } from "@/lib/occupant";
import { notShown } from "@/lib/myBuilding";
import { myDefectLines, photoHref } from "@/lib/myDefects";
import { ANSWER_COOKIE, decodeSaid } from "@/lib/myParticipation";
import { reportDefect } from "./actions";

/**
 * Rule: PM-MNT-014, PM-DOC-009, PM-SYS-015 — Дефекти: a resident reports a defect with photographs and its place, and
 * sees their own reports with their status and photographs. The units offered are those they hold here; the API decides every read and
 * write. Server-rendered, no client script.
 */
// Rule: PM-MNT-014, PM-DOC-009, PM-SYS-015
export default async function MyDefects({ params }: { params: Promise<{ entranceId: string }> }) {
  await connection();
  const { entranceId } = await params;
  const held = await api.GET("/api/registry/me/units", {}).catch(() => null);
  // Rule: PM-SEC-002 — an occupant of this entrance and nothing more asks for none of what follows
  if (occupantOnly(held?.data, { entranceId })) return <><p><a href="/my">← Начало</a></p><h1>Дефекти</h1><p>{occupantRefusal("сигналите за дефекти")}</p></>;
  const mine = await api.GET("/api/maintenance/entrances/{entranceId}/defect-reports/mine", { params: { path: { entranceId } } }).catch(() => null);
  const units = new Map((held?.data ?? []).filter((u) => u.entranceId === entranceId).map((u) => [u.unitId, u.designation]));
  const said = decodeSaid((await cookies()).get(ANSWER_COOKIE)?.value, `/my/building/${entranceId}/defects`);
  return (
    <>
      <p><a href={`/my/building/${encodeURIComponent(entranceId)}`}>← Моят вход</a></p>
      <h1>Дефекти</h1>
      {said && <p className="said" role="alert">{"done" in said ? said.done : said.refused}</p>}

      <section className="period">
        <h2>Подайте сигнал</h2>
        <form action={reportDefect}>
          <input type="hidden" name="entrance" value={entranceId} />
          <label className="field">Ваш обект (ако дефектът е в него)
            <select name="unit" defaultValue="">
              <option value="">— не, в обща част —</option>
              {[...units].map(([id, designation]) => <option key={id} value={id}>{designation}</option>)}
            </select>
          </label>
          <label className="field">или обща част (напр. покрив, асансьор)<input type="text" name="commonPart" maxLength={200} /></label>
          <label className="field">Какво не е наред<textarea name="description" rows={4} required maxLength={2000} /></label>
          <label className="field">Снимки (общо до 15 MB)<input type="file" name="photo" accept="image/*" multiple required /></label>
          <label className="field">Кога са направени — нужно само ако снимката не носи часа си<input type="datetime-local" name="capturedAt" /></label>
          <button type="submit">Подай сигнала</button>
        </form>
      </section>

      <section className="period">
        <h2>Моите сигнали</h2>
        {!mine?.data ? <p>{notShown(mine, "сигналите ви")}</p>
          : mine.data.length === 0 ? <p>Не сте подавали сигнали.</p>
          : <ul>{myDefectLines(mine.data, (id) => units.get(id)).map((d) => (
              <li key={d.id}>
                <span>{d.what}<small>{d.how}</small>
                  {/* closed until asked for: a lazy picture inside it is not downloaded before (PM-SYS-015) */}
                  {d.photos.length > 0 && (
                    <details><summary>Снимки: {d.photos.length}</summary>
                      {d.photos.map((p, n) => <img key={p} src={photoHref(entranceId, p)} alt={`Снимка ${n + 1}`} loading="lazy" style={{ maxWidth: "100%" }} />)}
                    </details>
                  )}
                </span>
                <b>{d.status}{d.overdue ? " · просрочен" : ""}</b>
              </li>
            ))}</ul>}
      </section>
    </>
  );
}
