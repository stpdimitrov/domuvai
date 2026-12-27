import { connection } from "next/server";
import { cookies } from "next/headers";
import { api } from "@/lib/api/client";
import { currentSession } from "@/lib/auth/server";
import { decodeSaid } from "@/lib/myParticipation";
import { ANSWER_COOKIE, myProtocolHref, myProtocolView } from "@/lib/myProtocol";
import { unansweredBy } from "@/lib/refusal";
import { signProtocol } from "./actions";

/**
 * Rule: PM-DOC-003, PM-SEC-002, PM-SYS-015 — Констативен протокол: one of the signatories reads it and signs it for
 * themself (WEB-152). There is no list: the page is reached by a link that carries the protocol's id. The ids in the
 * path are never trusted — the API decides the read, and its refusal is shown in its words, with nothing to sign.
 * A signature is offered only under a text that was shown. Server-rendered, no client script.
 */
// Rule: PM-DOC-003, PM-SEC-002, PM-SYS-015
export default async function MyProtocol({ params }: { params: Promise<{ entranceId: string; documentId: string }> }) {
  await connection();
  const { entranceId, documentId } = await params;
  const head = <><p><a href="/my">← Начало</a></p><h1>Констативен протокол</h1></>;
  const page = myProtocolHref(entranceId, documentId);
  const session = await currentSession();
  if (!session || !page) return <>{head}<p>{!session ? "Тук не се влиза с профил." : "Връзката към протокола не е пълна."}</p></>;
  const path = { entranceId, documentId };
  const said = decodeSaid((await cookies()).get(ANSWER_COOKIE)?.value, page);
  const read = await api.GET("/api/evidence/entrances/{entranceId}/constative-protocols/{documentId}", { params: { path } }).catch(() => null);
  if (!read?.data) return <>{head}<p role="alert">{unansweredBy(read, "протокола")}</p></>;
  const [text, me] = await Promise.all([
    api.GET("/api/evidence/entrances/{entranceId}/documents/{documentId}/content", { params: { path }, parseAs: "text" }).catch(() => null),
    api.GET("/api/identity/me", {}).catch(() => null),
  ]);
  const p = myProtocolView(read.data, me?.data?.partyId);
  const shown = typeof text?.data === "string" ? text.data : null;
  return (
    <>
      {head}
      {said && "done" in said && <p className="said" role="status">{said.done}</p>}
      {said && "refused" in said && <p className="said" role="alert">{said.refused}</p>}
      <p>{`Съставен на ${p.drawnOn}. ${p.state}`}</p>
      {shown !== null ? <p className="rules-text">{shown}</p> : <p role="alert">{unansweredBy(text, "текста на протокола")}</p>}
      <h2>Положени подписи</h2>
      {p.signatures.length ? <ul>{p.signatures.map((s, i) => <li key={i}>{s}</li>)}</ul> : <p>Още няма.</p>}
      {p.mine && <p>Вие сте подписали протокола.</p>}
      {!me?.data && <p role="alert">{unansweredBy(me, "профила ви")}</p>}
      {p.offersSigning && shown !== null && (
        <form action={signProtocol}>
          <input type="hidden" name="entrance" value={entranceId} />
          <input type="hidden" name="document" value={documentId} />
          <p>Подписвате от свое име, веднъж; подписът не се изтрива.</p>
          <button type="submit">Подпиши протокола</button>
        </form>
      )}
    </>
  );
}
