-- Rule: PM-DEBT-011 — whether a version of the internal rules permits a notice posted at the entrance to list the units
-- that owe, by their designation alone. Never a name, never an amount: the notice cannot carry either. A version recorded
-- before this column existed, or one that says nothing, does not permit it. The act log keeps what was recorded.
ALTER TABLE identity_org.house_rules_version ADD COLUMN debtor_units_may_be_posted boolean NOT NULL DEFAULT false;
ALTER TABLE identity_org.house_rules_act ADD COLUMN debtor_units_may_be_posted boolean;
