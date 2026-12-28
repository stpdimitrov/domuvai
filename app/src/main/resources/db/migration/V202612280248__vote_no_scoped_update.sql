-- SEC10-08 review — Rule: PM-VOTE-014, PM-SEC-004. A vote is only ever added. The one change its table lets through, the
-- one-off sealing (V202612280122), runs as SYSTEM under the login itself; the scoped role of a request has no use for
-- UPDATE, and now does not hold it. paper_decision keeps it: a request locks its row FOR UPDATE.
REVOKE UPDATE ON assembly.vote FROM domuvai_scoped;
