-- PM-GA-003 (CNS-02): the day the owners' demand reached the board (manager). The petitioners convene only once the
-- board's term to convene, counted from that day, has run. An unlock stored before this migration has none.
ALTER TABLE assembly.petition_unlock ADD COLUMN demand_served_on date;
