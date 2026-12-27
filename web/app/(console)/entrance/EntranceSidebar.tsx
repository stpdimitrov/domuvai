"use client";

import Link from "next/link";
import { usePathname, useSearchParams } from "next/navigation";

// Firm-level shortcuts sit above the entrance's own sections. A "#" has no screen behind it yet.
// The entrance's own screens carry `?entrance=` on, so the sidebar stays on the entrance being looked at.
const FIRM: { label: string; href: string; due?: string }[] = [
  { label: "Портфейл", href: "/portfolio" },
  { label: "Задължения", href: "/debts" },
  { label: "Съответствие на фирмата", href: "/compliance" },
  { label: "Регистър на входове и лица", href: "/registry" },   // carries the entrance: a party is registered in it (WEB-82)
];

const ENTRANCE: { label: string; href: string; due?: string }[] = [
  { label: "Статутен календар", href: "/entrance" },
  { label: "Календар на задълженията", href: "/entrance/obligations" },
  { label: "Обявени съобщения", href: "/entrance/posted-notices" },
  { label: "Обекти и идеални части", href: "/entrance/units" },
  { label: "Общи части", href: "/entrance/common-parts" },
  { label: "Приходи от общи части", href: "/entrance/common-income" },
  { label: "Книга на етажната собственост", href: "/entrance/book" },
  { label: "Живущи в обектите", href: "/entrance/household" },
  { label: "Животни и отсъствия", href: "/entrance/animals" },
  { label: "Декларации за книгата", href: "/entrance/declarations" },
  { label: "Начисления", href: "/entrance/charges" },
  { label: "Каса и фонд", href: "/entrance/fund" },
  { label: "Банкови сметки", href: "/entrance/fund/accounts" },
  { label: "Разходване на фонда", href: "/entrance/fund/disbursements" },
  { label: "Предаване на фонда", href: "/entrance/fund/handover" },
  { label: "План на фонда", href: "/entrance/fund/adequacy" },
  { label: "Бюджет и годишен отчет", href: "/entrance/budget" },
  { label: "Месечни отчети", href: "/entrance/reports" },
  { label: "Отчети на контрольора", href: "/entrance/cashbox-reports" },
  { label: "Плащания", href: "/entrance/payments" },
  { label: "Сметка на обект", href: "/entrance/statement" },
  { label: "Общи събрания", href: "/entrance/assembly" },
  { label: "Справка по ЗМДТ", href: "/entrance/zmdt" },
  { label: "Заявления за контейнери", href: "/entrance/containers" },
  { label: "Обявление за задълженията", href: "/entrance/arrears-notice" },
  { label: "Изпълнение на решенията", href: "/entrance/execution" },
  { label: "История на решенията", href: "/entrance/binding-decisions" },
  { label: "Петиции за събрание", href: "/entrance/petitions" },
  { label: "Решения на хартия", href: "/entrance/paper-decisions" },
  { label: "Правилник за вътрешния ред", href: "/entrance/internal-rules" },
  { label: "Мандати и входове", href: "/entrance/mandates" },
  { label: "Екип и правомощия", href: "/entrance/staff" },
  { label: "Договор с фирмата", href: "/entrance/firm-contract" },
  { label: "Предавателен пакет", href: "/entrance/handover-pack" },
  { label: "Внасяне на таблица", href: "/entrance/intake" },
  { label: "Задължения", href: "/debts" },
  { label: "Доставчици и договори", href: "#" },
  { label: "Документи", href: "#" },
  { label: "Ремонтни поръчки", href: "/entrance/work-orders" },
  { label: "Сигнали за дефекти", href: "/entrance/defects" },
  { label: "Съоръжения и проверки", href: "/entrance/assets" },
  { label: "Общи съоръжения", href: "/entrance/shared-facilities" },
  { label: "Технически паспорт", href: "/entrance/passport" },
  { label: "План за ремонти", href: "/entrance/repair-plan" },
  { label: "Нарушения", href: "/entrance/violations" },
  { label: "Констативни протоколи", href: "/entrance/constative-protocols" },
  { label: "Преписки за съд", href: "/entrance/case-files" },
  { label: "Енергийни програми", href: "/entrance/energy" },
  { label: "Въпроси към домоуправителя", href: "/entrance/escalations" },
  { label: "Режим на асистента", href: "/entrance/assistant-mode" },
  { label: "Лични данни", href: "/entrance/personal-data" },
];

function Item({ label, href, due, active }: { label: string; href: string; due?: string; active: boolean }) {
  return (
    <Link href={href} className={`nav-item${active ? " active" : ""}`}>
      <span>{label}</span>
      {due && <span className="due">{due}</span>}
    </Link>
  );
}

export default function EntranceSidebar() {
  const pathname = usePathname();
  const asked = useSearchParams().getAll("entrance");
  const entrance = asked.length === 1 ? asked[0] : null;      // a repeated one names no entrance, as the screens read it
  const own = (href: string) => (entrance && (href.startsWith("/entrance") || href === "/registry") ? `${href}?entrance=${encodeURIComponent(entrance)}` : href);
  return (
    <aside className="sidebar">
      <div className="sidebar-brand">
        <svg width="18" height="18" viewBox="0 0 24 24" fill="currentColor" style={{ color: "#14584A", flex: "none" }}>
          <path d="M3 3.5h18v3.4H3z" />
          <path d="M3 10.3h13.2v3.4H3z" />
          <path d="M3 17.1h8.4v3.4H3z" />
        </svg>
        <span>Етаж</span>
      </div>

      <div className="sidebar-section">Фирма</div>
      {FIRM.map((i) => (
        <Item key={i.label} {...i} href={own(i.href)} active={i.href !== "#" && pathname === i.href} />
      ))}

      <div className="sidebar-section">Вход</div>
      {ENTRANCE.map((i) => (
        <Item key={i.label} {...i} href={own(i.href)} active={i.href !== "#" && pathname === i.href} />
      ))}
    </aside>
  );
}
