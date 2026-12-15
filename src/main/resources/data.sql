INSERT IGNORE INTO mock_course_order (order_id, user_id, course_title, grade_level, paid_amount, order_status) VALUES
('XHS20261201001', 1001, '小学三年级防溺水主题班会课件全套（PPT+逐字稿+教案）', '小学三年级', 39.90, 'DELIVERED'),
('XHS20261201002', 1002, '六年级期中家长会高效沟通课件（26页PPT+家长群话术）', '小学六年级', 49.90, 'DELIVERED'),
('XHS20261201003', 1003, '小学四年级防校园欺凌主题班会课件全套', '小学四年级', 29.90, 'DELIVERED'),
('XHS20261201004', 1004, '一年级入学适应期家长会课件与说课稿套包', '小学一年级', 35.00, 'DELIVERED'),
('XHS20261201005', 1005, '二年级寒假安全教育班会课件（PPT+场景图+文案）', '小学二年级', 39.90, 'DELIVERED'),
('XHS20261201006', 1006, '五年级防电信诈骗与网络安全主题班会课件', '小学五年级', 42.00, 'DELIVERED'),
('XHS20261201007', 1007, '初一新生适应与家校共育家长会全套课件', '初中一年级', 59.90, 'DELIVERED'),
('XHS20261201008', 1008, '小学通用感恩节主题班会课件（24页+逐字稿）', '小学通用', 29.90, 'DELIVERED'),
('XHS20261201009', 1009, '三年级心理健康与情绪管理班会课件全套', '小学三年级', 39.90, 'DELIVERED'),
('XHS20261201010', 1010, '六年级毕业季主题班会全套交付包（含35组教室图）', '小学六年级', 68.00, 'DELIVERED');

INSERT IGNORE INTO mock_delivery_record (delivery_id, order_id, netdisk_url, extract_code, download_count, max_downloads, delivery_status) VALUES
(1, 'XHS20261201001', 'https://pan.baidu.com/s/1xhsCourse001', 'A8K2', 0, 3, 'SENT'),
(2, 'XHS20261201002', 'https://pan.baidu.com/s/1xhsCourse002', 'B7M9', 2, 3, 'SENT'),
(3, 'XHS20261201003', 'https://pan.baidu.com/s/1xhsCourse003', 'C4Q1', 3, 3, 'LIMIT_REACHED'),
(4, 'XHS20261201004', 'https://pan.baidu.com/s/1xhsCourse004', 'D9W5', 1, 3, 'SENT'),
(5, 'XHS20261201005', 'https://pan.baidu.com/s/1xhsCourse005', 'E2N6', 0, 3, 'LINK_EXPIRED'),
(6, 'XHS20261201006', 'https://pan.baidu.com/s/1xhsCourse006', 'F5R8', 1, 3, 'SENT'),
(7, 'XHS20261201007', 'https://pan.baidu.com/s/1xhsCourse007', 'G3T7', 3, 3, 'LIMIT_REACHED'),
(8, 'XHS20261201008', 'https://pan.baidu.com/s/1xhsCourse008', 'H6Y4', 0, 3, 'SENT'),
(9, 'XHS20261201009', 'https://pan.baidu.com/s/1xhsCourse009', 'J1P3', 1, 3, 'SENT'),
(10, 'XHS20261201010', 'https://pan.baidu.com/s/1xhsCourse010', 'K8V2', 2, 3, 'SENT');

INSERT IGNORE INTO after_sales_policy (policy_id, policy_code, category, title, keywords, content, max_auto_amount) VALUES
(1, 'POL_VIRTUAL_NO_DOWNLOAD', 'REFUND', '虚拟课件未下载全额退款规则', '退款,未下载,没看,退货,全额', '数字课件属于虚拟交付包（含PPTX、4份DOCX教案逐字稿）。若后台核查网盘下载次数为0次（未解压下载），可支持全额退款；需经售后主管审批后原路退回。', 100.00),
(2, 'POL_VIRTUAL_DOWNLOADED_PARTIAL', 'REFUND', '已下载课件部分退款或折价规则', '退款,已下载,不想要,部分退款,格式', '若后台显示网盘资源已发生下载（download_count >= 1），因数字内容可复制特性原则上不支持全额无理由退款；存在版本错发或格式缺失时，可申请部分退款（如50%）或改由主管核定退款金额。', 50.00),
(3, 'POL_WRONG_GRADE_EXCHANGE', 'REISSUE_DELIVERY', '买错年级/主题换发交付包规则', '换年级,买错,三年级,四年级,五年级,六年级,补发,重发', '老师拍错年级版本时，核验订单后可申请一次同主题跨年级课件交付包补发，由主管审批后生成新网盘提取码。', 0.00),
(4, 'POL_LINK_EXPIRED_OR_LIMIT', 'REISSUE_DELIVERY', '网盘链接失效或下载次数超限补发规则', '失效,打不开,下载次数,超限,补发,链接,网盘', '每个订单默认最多下载3次。若出现链接过期（LINK_EXPIRED）或达到下载上限（LIMIT_REACHED），核实订单后可由主管审批重发新网盘提取码。', 0.00),
(5, 'POL_COUPON_COMPENSATION', 'REISSUE_COUPON', '交付延迟或体验补偿优惠券规则', '优惠券,补偿,体验,满减,补券,致歉', '因版本适配或交付沟通造成老师备课体验不佳时，可申请补发店铺无门槛优惠券（单次上限50元），需经主管审批后发放。', 50.00),
(6, 'POL_REFUND_UPPER_BOUND', 'SECURITY', '退款资金安全硬边界规则', '上限,实付金额,越权,风控,安全', '任何退款金额必须严格大于0且不得超过订单实付金额（paid_amount），禁止Agent直接执行资金打款，必须经由人工审批单确认终审参数后异步幂等执行。', 0.00);
