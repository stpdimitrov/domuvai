import { PURPOSES } from "@/lib/spending";

/**
 * The fund spending mark a decision may carry (WEB-80), inside a form that closes an item or records a paper decision: a purpose,
 * and a ceiling in euros only where one was voted. Both are optional; the action turns them into the mark (`spendingOf`).
 */
// Rule: PM-FUND-006
export default function SpendingFields({ values }: { values?: Record<string, string | undefined> }) {
  return (
    <>
      <label>
        Разход от фонда за ремонт — цел
        <select name="spendingPurpose" defaultValue={values?.spendingPurpose ?? ""}>
          <option value="">не е разход от фонда</option>
          {PURPOSES.map((p) => <option key={p.value} value={p.value}>{p.label}</option>)}
        </select>
      </label>
      <label>
        Гласуван таван, € (ако има)
        <input type="text" name="spendingCeiling" inputMode="decimal" defaultValue={values?.spendingCeiling} autoComplete="off" placeholder="напр. 12500,00" />
      </label>
    </>
  );
}
