-- Issue 173: what a hold names is read by the hold, and a share by whom it reaches - and by neither was there an index
-- the planner could use: the partial ones serve only a query that asks for a file, or for a folder.
CREATE INDEX ix_legal_hold_item_hold ON legal_hold_item (hold_id, id DESC);
-- Asked at every delete, move and purge: whether any hold stands at all.
CREATE INDEX ix_legal_hold_standing ON legal_hold (id) WHERE released_at IS NULL;
CREATE INDEX fk_access_share_user ON access_share (user_id) WHERE user_id IS NOT NULL;
CREATE INDEX fk_access_share_role ON access_share (role_id) WHERE role_id IS NOT NULL;
CREATE INDEX fk_access_share_unit ON access_share (org_unit_id) WHERE org_unit_id IS NOT NULL;
