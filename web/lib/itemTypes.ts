// The item types the law names (PM-VOTE-002, PM-VOTE-004), as the api names them. Which majority each takes,
// and whether counsel has confirmed it, is the api's to say when the item is added — never this list's.
export const TYPES = [
  { value: "GENERAL", label: "общ въпрос" },
  { value: "EXTENSION", label: "надстрояване и пристрояване" },                  // Rule: PM-VOTE-003
  { value: "USEFUL_EXPENSE", label: "полезни разходи" },                         // Rule: PM-VOTE-005
  { value: "CREDIT", label: "вземане на кредит" },                               // Rule: PM-VOTE-005
  { value: "MAJOR_REPAIR", label: "основен ремонт" },                            // Rule: PM-VOTE-007
  { value: "MAJOR_RENEWAL", label: "основно обновяване" },                       // Rule: PM-VOTE-007
  { value: "ENERGY_EFFICIENCY", label: "мерки за енергийна ефективност" },       // Rule: PM-VOTE-007
  { value: "COMMON_PART_USE_RIGHT", label: "право на ползване или смяна на предназначението на общи части" },
  { value: "EXPULSION", label: "изключване на собственик, ползвател или обитател" },   // Rule: PM-VOTE-006
  { value: "ADVERTISING", label: "поставяне на рекламни съоръжения" },              // Rule: PM-VOTE-010
  { value: "DISTRICT_HEATING_OR_GAS", label: "присъединяване към топлоснабдяване или газоснабдяване" },   // Rule: PM-VOTE-010
  { value: "COMMON_PART_LETTING", label: "отдаване под наем на общи части" },       // Rule: PM-VOTE-010
  { value: "UTILITY_OR_EV_CHARGING", label: "присъединяване към водоснабдяване или електроснабдяване, зарядни точки за електромобили" },   // Rule: PM-VOTE-010
  { value: "DEBT_RELIEF", label: "опрощаване, отсрочване или разсрочване на задължения" },   // Rule: PM-VOTE-010
  { value: "BOARD_ELECTION", label: "избор на управителен съвет (управител)" },     // Rule: PM-VOTE-010
  { value: "MAINTENANCE_OUTSOURCING", label: "възлагане на поддържането на общите части на външни лица" },   // Rule: PM-VOTE-010
  { value: "RUNNING_COST_SPLIT", label: "разпределяне на разходите за управление и поддържане" },   // Rule: PM-VOTE-010
  { value: "PM_DELEGATION", label: "възлагане на управлението на професионален управител" },   // Rule: PM-GOV-010
  { value: "LUXURY_EXPENSE", label: "луксозни разходи" },                         // Rule: PM-MNT-001 — no majority confirmed yet: the api refuses it, naming the question
];
