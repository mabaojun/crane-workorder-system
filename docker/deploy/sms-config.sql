-- 短信通知配置项（幂等）：只补新键，不覆盖已修改的值
INSERT INTO sys_config (config_key, config_value, value_type, group_name, description) VALUES
  ('sms.enabled',                 'false',      'BOOLEAN', 'sms', '短信通知总开关；开启后按下方事件开关发送'),
  ('sms.mock',                    'true',       'BOOLEAN', 'sms', '短信模拟模式：true 只落通知记录不调用通道，便于联调'),
  ('sms.provider',                'tencent',    'STRING',  'sms', '短信通道：tencent=腾讯云短信'),
  ('sms.tencent.secret_id',       '',           'STRING',  'sms', '腾讯云 SecretId（仅后台可见）'),
  ('sms.tencent.secret_key',      '',           'STRING',  'sms', '腾讯云 SecretKey（仅后台可见）'),
  ('sms.tencent.sdk_app_id',      '',           'STRING',  'sms', '腾讯云短信 SdkAppId'),
  ('sms.tencent.sign_name',       '',           'STRING',  'sms', '腾讯云短信签名（需已审核通过）'),
  ('sms.tencent.region',          'ap-guangzhou','STRING', 'sms', '腾讯云短信地域，默认 ap-guangzhou'),
  ('sms.tpl.demand_created',      '',           'STRING',  'sms', '模板：客户下单通知管理员（参数：客户名,需求单号,联系电话,施工地址,期望时间）'),
  ('sms.tpl.order_dispatched',    '',           'STRING',  'sms', '模板：工单下发提醒司机接单（参数：工单号,任务名,客户名,客户电话,施工地址,计划时间）'),
  ('sms.tpl.order_accepted',      '',           'STRING',  'sms', '模板：接单成功通知客户（参数：工单号,任务名,司机姓名,司机电话,车牌号,施工地址,计划时间）'),
  ('sms.admin_phones',            '',           'STRING',  'sms', '接收客户下单短信的管理员手机号，英文逗号分隔；留空=全部管理员'),
  ('sms.event.demand_created',    'true',       'BOOLEAN', 'sms', '客户下单通知管理员开关'),
  ('sms.event.order_dispatched',  'true',       'BOOLEAN', 'sms', '工单下发提醒司机接单开关'),
  ('sms.event.order_accepted',    'true',       'BOOLEAN', 'sms', '司机接单通知客户开关')
ON DUPLICATE KEY UPDATE description = VALUES(description);
