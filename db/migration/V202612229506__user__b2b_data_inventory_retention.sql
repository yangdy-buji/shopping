-- 归属：user。补正 V202612229464、V202612229482 写超长、被 INSERT IGNORE 截断的三行留存说明（data_inventory.retention 是 VARCHAR(64)）。
UPDATE data_inventory SET retention = '24 months after last contact; 24 hours if unattached' WHERE id = 5905 AND module = 'b2b';
UPDATE data_inventory SET retention = '90 days if anonymous; else 24 months after last contact' WHERE id IN (5912, 5913) AND module = 'chat';
