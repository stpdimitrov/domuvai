import { connection } from "next/server";
import { api } from "@/lib/api/client";
import { chosenEntrance, myEntrances } from "@/lib/myAssistant";
import { notShown } from "@/lib/myBuilding";
import { Assistant } from "./Assistant";

/**
 * Rule: PM-AI-011, PM-SYS-015 — Асистент: a resident asks about an entrance they hold a unit in, and can always hand
 * the question to its manager. The entrances are those the API says this person holds; a link picks another.
 */
// Rule: PM-AI-011, PM-SYS-015
export default async function AssistantPage({ searchParams }: { searchParams: Promise<{ entrance?: string | string[] }> }) {
  await connection();
  const held = await api.GET("/api/registry/me/units", {}).catch(() => null);
  const mine = myEntrances(held?.data ?? []);
  const entrance = chosenEntrance(mine, (await searchParams).entrance);
  return (
    <>
      <h1>Асистент</h1>
      {!held?.data ? <p>{notShown(held, "обектите ви")}</p>
        : !entrance ? <p>Нямате вписани обекти. Обърнете се към управителя.</p>
        : (
          <>
            <p>{mine.map((e) => e.id === entrance.id ? <b key={e.id}>{e.label} </b> : <a key={e.id} href={`/my/assistant?entrance=${encodeURIComponent(e.id)}`}>{e.label} </a>)}</p>
            <Assistant key={entrance.id} entranceId={entrance.id} />
          </>
        )}
    </>
  );
}
