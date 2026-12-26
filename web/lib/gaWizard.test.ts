import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { deadlineOf, stepOf, STEPS, type Wizard } from "./gaWizard.ts";

const date = (d: string) => `ден ${d}`, time = (t: string) => `час ${t}`;
const source = (f: string) => readFileSync(new URL(`../app/(console)/entrance/assembly/${f}`, import.meta.url), "utf8");

test("PM-PMC-015 a first-time domoupravitel is walked through a lawful assembly, step by step, to its end", () => {
  const agenda = [{ id: "a" }, { id: "b" }];
  const draft = { status: "DRAFT", agenda: [] };
  const open = { status: "OPEN", agenda, minutesDueOn: "2027-02-01" };
  const walk: [Wizard, string, string | undefined][] = [   // what the mocked API answers at each point
    [{}, "convene", undefined],
    [{ assembly: draft }, "agenda", undefined],
    [{ assembly: { ...draft, agenda } }, "notice", undefined],
    [{ assembly: { status: "NOTICED", agenda }, quorum: { opensFrom: "T1" } }, "sitting", "Заседанието може да започне най-рано на час T1."],
    [{ assembly: open }, "votes", "Протоколът трябва да е изготвен до ден 2027-02-01."],
    [{ assembly: open, closed: ["a"] }, "votes", "Протоколът трябва да е изготвен до ден 2027-02-01."],
    [{ assembly: { ...open, minutesOverdue: true }, closed: ["a", "b"] }, "protocol", "Протоколът трябва да е изготвен до ден 2027-02-01 — срокът е изтекъл."],
    [{ assembly: open, closed: ["a", "b"], posted: { annulmentCloses: "2027-03-01" } }, "done", "Решенията могат да се обжалват до ден 2027-03-01."],
  ];
  for (const [answers, step, deadline] of walk) {
    assert.equal(stepOf(answers), step);
    assert.equal(deadlineOf(answers, date, time), deadline);
  }
  assert.deepEqual([...new Set(walk.map(([, s]) => s))], STEPS.map((s) => s.id), "every step is reached, in order");
});

test("PM-PMC-015 each step acts through the assembly screen's own forms, only in a self-managed deployment, and stays in the wizard", () => {
  const wizard = source("wizard/page.tsx");
  for (const form of ["ConveneForm", "AgendaForm", "NoticeForm", "ProxyForm", "AttendanceForm", "SittingForm", "VoteForm", "CloseForm", "ProtocolForm"]) {
    assert.match(wizard, new RegExp(`<${form} `), form);
  }
  assert.match(wizard, /if \(await isProfessional\(\)\) redirect\("\/entrance\/assembly"\)/);
  assert.match(source("page.tsx"), /\{!professional && .*\/entrance\/assembly\/wizard\?/);
  const actions = source("actions.ts");
  assert.doesNotMatch(actions, /redirect\(`\/entrance/, "every act returns to the screen it was sent from");
  assert.match(actions, /"\/entrance\/assembly\/wizard" : "\/entrance\/assembly"/);
});
