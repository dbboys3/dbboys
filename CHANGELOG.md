### 20261207
调整mysql live测试为db.mysql迁移至db.gbase8s.mysql
拆分mysql live测试为创建导出测试和迁移测试
将mysql全类型测试DDL拆分为config目录SQL配置
迁移测试移入migration目录并使用一对一properties配置
修复mysql迁移丢失UNSIGNED修饰
修复mysql CHECK约束字符集introducer和转义引号
修复mysql函数默认值迁移到gbase8s mysql模式缺少括号
修复mysql JSON默认值字符集introducer导致默认值丢失
修复mysql生成列表达式和存储类型迁移丢失
修复gbase8s mysql模式导出DDL部分场景错误  

### 20261206  
新增GBase 8s GBase/MySQL/Oracle模式DDL导出实机测试
修复GBase 8s DDL导出外键缺少ON DELETE/ON UPDATE引用动作
修复GBase 8s MySQL模式时间戳类型导出为TIMESTAMP
修复各数据库元数据操作SQL按平台使用双引号、反引号或方括号引用  
修复dameng元数据列表无法删除模式  
修复dameng模式导入导出异常问题  
修复跨库迁移和表粘贴丢失表级UNIQUE、CHECK约束  
修复Oracle自动命名的用户CHECK约束被GENERATED过滤而丢失  
修复Oracle迁移到MySQL或MySQL模式时CHECK表达式保留双引号标识符  
修复部分表粘贴外键语法未正常转换  
修复创建触发器等语句包含:NEW.AGE等写法被识别为变量  
修复sqlite数据库连接编辑丢失浏览按钮  
修复GBase 8s粘贴到GBase 8s未正常获取索引  
修复GBase 8s粘贴丢失comment  
修复GBase 8s获取当前sqlmode可能出现误判  
修复GBase 8s无法删除包、类型  
修复GBase 8s导入库、导入sql未按sqlmode方言解析执行报错  
修复oracle导出触发器缺少/  
修复mysql迁移索引数量和列表不对  
修复gbase8s mysql模式datetime default current_timestamp默认值错误  
修复gbase8s 导出库mysql模式的外键语法错误  
修复新建迁移任务保存和关闭按钮无法点击  
修复gbase8s迁移触发器到gbase8s END变为EN  
修复迁移、粘贴中视图、序列、同义词未按方言转义  
修复dameng用户列表含系统默认生成表  
修复customtableview内容接近表格高度滚动卡死异常  
修复sql面板连接正在进行切换后未终止连接，库选择未禁用  
优化安装卸载错误信息提示、少于100字直接弹出、多于100字提示检查日志  
优化导入导出、复制粘贴、迁移逻辑  
优化测试代码提交git  
优化images文件夹移入resources  
优化元数据列表增加绿色连接标记  
优化UI界面，整体色系优化    

### 20261129
新增支持Kingbase支持  
新增OpenGauss支持  
新增GBase 8c支持  
新增常用SQL脚本列表支持  
新增GBase 8s onlog解析支持  
新增表复制粘贴支持相关索引、外键、触发器同步创建  
新增元数据列表支持删除TYPE功能  
修复GBase 8s安装优化参数小概率失败  
修复迁移表列表里的表明第一个下划线丢失  
修复ssh文件夹删除未删除所属连接  
修复oracle plsql在END就结束语句  
修复自定义tableview内容接近表格高度时滚动卡顿  
优化dameng数据库sql界面显示当前sqlmode  
优化多选数据库连接可移动、删除  
优化查询结果集游标持续打开调整为获取下一页重新执行  
优化表复制导出共用迁移逻辑  
优化informix、gbase8s安装以服务方式自启  
优化图形化安装增加日志输出  
优化安装统一内核调整方法  

### 20261115
新增DB2支持  
新增用户导出导入功能  
修复所有树视图悬浮时横向滚动条反复显隐导致界面晃动  
修复Dameng驱动缺少依赖打包后连接报错  
修复Oracle/Dameng拖动模式打开sql编辑器没有切换模式  
修复Oracle导出模式中的序列部分导出了系统序列报错  
修复当前行号周边部分分辨率下可能出现当前行背景色  
变更创建数据库连接增加数据库名称输入  
变更右键菜单删除调整到最后  

### 20261108
新增SQL Server数据库支持    
新增SQL错误行高亮提示  
修复表格拖动选中滚动条不联动  
修复Oracle SYS登录报错28009  
修复PostgreSQL获取表结构DDL报错  
修复PostgreSQL导入csv timestamp类型报错  
修复sql窗口连接正在连接时可点击执行且无法停止  
修复执行计划面板滚动条透明出现下面面板内容  
变更连接拖动到右侧为打开SQL编辑  
优化浅色主题UI      

### 20260915
新增dbboys技术白皮书  
新增表以外其他数据库对象复制粘贴   
新增支持结果集批量粘贴修改  
修复元数据含子菜单的菜单随机默认高亮  
优化粘贴弹出框UI，增加边框，输入框改用自定义输入框  
优化统一DBboys为dbboys  
优化下载/导出字体大小与后台任务字体一致  

### 20260823
新增postgresql安装、卸载、实例管理  
新增支持同构、异构库表复制粘贴，支持where过滤    
修复数据迁移informix/gbase8s serial到oracle映射错误  
修复oracle/dameng获取表ddl缺少索引等信息  
修复informix/gbase8s元数据部分表行数显示错误  
修复gbase8s元数据部分索引名称带表名  
修复ssh 窗口大小变化导致非当前窗口图标缩放呼吸  
修复ssh 粘贴后滚动条没滚动到最后  
修复sftp传输完成未刷新列表  
优化远程安装、卸载ssh可选已有连接和密钥支持  
优化去掉gbase getddl去掉-ss输出  


### 20260816
新增数据库迁移功能  
修复结果集表格没有结果集时无水平滚动条  
修复mysql模式下的collate属性支持  
修复ssh粘贴每行多出一个空行  
修复ssh 输入*不显示  
修复ssh 拖动选区可能起始位置变动  
修复ssh nmon top等刷新数据后没取消选区  
优化调大UI字体，增大0.5-2px不等  
优化减小元数据列表高度间距  
优化缩小元数据列表箭头背景色  


### 20260802
新增postgresql支持  
修复sftp无法删除非空文件夹  
修复arm sz传输大文件卡死失败  
修复gbase8s/informix双击表没有正确勾选主键  
修复gbase8s导出库主键错误  
优化sql解析下放到方言，根据sqlmode或dbtype解析  
优化方言家族化合并重复代码  
优化元数据列表模型支持两层结构、三层结构  
优化工程结构及部分代码重构  
  
### 20260726
新增informix11.5支持  
新增dameng安装、卸载、实例管理  
新增ssh终端支持sz/rz（ZModem协议）文件传输  
新增ssh sftp文件传输  
新增ssh 支持字体缩放  
新增eddsa-0.3.0.jar  
新增sshd-common-2.19.0.jar  
新增sshd-core-2.19.0.jar  
新增sshd-sftp-2.19.0.jar  
删除jsch-2.27.6.jar  
修改ssh 连接组件jsch为sshd  
修改gbase8s/informix 分片表rowid使用ifx_row_id  
修复ssh top出现滚动条不显示第一行  
修复ssh 界面最大化后光标丢失   
修复ssh arm nmon没对齐  
修复ssh 最大化光标丢失  
修复ssh 界面缩放滚动条异常  
修复ssh less最后多一行空格  
修复ssh vi/more/less等选区未及时清理  
修复ssh 光标没有始终保持在最后  
修复ssh 记录日志部分异常  
修复md文档无hover  


### 20260719
新增ssh终端支持，增加ssh相关表     
新增oracle 11g支持   
新增支持oracle安装/卸载  
修复数据库连接ssh隧道连接缓存问题  
修复具备实例管理能力的数据库右键未显示实例管理菜单  
修复linux sqlite首次使用未正确安装jar  
修复展开元数据列表部分节点背景跳闪  
修复sql编辑右键AI助手hover文字高亮  
修复sql编辑替换相同文字后丢失高亮  
修复添加驱动可以手动输入非jar文件  
修复结果集5行鼠标滚轮滚动导致滚动条消失  
修复拖动sql编辑分隔符透视到后面文字  
修改实例管理里ssh连接失败提示  
修改gbase8s/informix rowid类型增加ifx_row_id判断  
删除智能补全开关及延迟参数  
优化按钮UI  


### 20260705 
新增SQL智能补全  
新增SSH隧道支持，表t_connect增加5个字段    
新增最近打开文件列表，默认SQL脚本路径调整为scripts  
新增SQL界面新增AI助手  
新增sqlite支持  
优化表格、全文检索结果集UI  
修复元数据连接中断后未提示是否重连    
修复gb18030字符集导出csv显示乱码  
修复默认库非sysmaster时创建非默认库字符集库报错  

### 20260628
项目目录结构重构  
新增html目录存放主页等信息     
新增linux arm、linux x86版本  
连接属性增加添加和删除     
表格行背景色单一色改为交替色  
优化UI界面  
删除GBase 8s文档里的PDF  
修复元数据列表失败连接导致此后创建的连接断开缺陷  
新增结果集右键菜单生成SQL  

### 20260525
修复打开第一个sql面板在某些分辨率缩放下ui异常  
修复部分缩放比例下弹出框边框丢失问题  
删除加载面板进度条  


### 20260524
openJDK 25.0.1升级到25.0.2  
openJFX 25.0.1升级到25.0.3  
修复sql编辑面板改选连接不上误报元数据连接断开  
修复通用JDBC未正常连接但不报错问题  0525"
新增mysql5.7适配  
新增mysql安装、卸载  
新增dameng数据库支持  
增加浅色主题  
增加锁表处理，双击查看会话，右键kill会话    
表格编辑增加选中背景色  
增加统一只读工具类  

 
### 20260517
增加deepseek 4.0pro模型  
增加GENERAL JDBC    
增加支持MYSQL  
修复部分gbase 8s ddl缺陷  

### 20260416
修复多个select同时执行内存泄露
修复组连接初始化实例信息缺陷
修复sql编辑面板执行超大sql文件（超10w行）内存泄漏
批量SQL增加显示成功与失败、增加点击过滤成功与失败项
新增结果集插入、删除行、保存、取消功能

### 20260412  
增加gbase mysql模式ddl支持  
完善oracle支持  
database类修改为catalog  
AI增加qwen3.6大模型、支持记忆开关  
帮助里增加适配列表  
增加长连接保活   

### 20260406
增加informix支持  
增加oracle支持

### 20260329
合并DDL代码（修复部分缺陷）  
元数据查看存储过程拼接错误修复  
预设多数据库支持，gbase走方言  
截图上边有白线框修复  
连接属性编辑、远程安装参数设置支持重置  
支持全库导出DDL，支持DDL导出前台显示进度  
查询结果集表头显示数据类型  

### 20260322
主题改为深色  
增加AI问答  

### 20260301
支持单表、多表导出csv、json、sql  
结果集导出由xlsx改为csv  
结果集大对象点击查看编辑  
支持DDL导出  
大sql文本高亮慢优化  
修复部分快捷键错误   
创建表删除最后一列错误修复    
查找面板UI异常修复  
忽略提交data、index、demo目录，并修改相关代码  

### 20260221
重构部分代码  
国际化语言支持  
优化部分UI  
修复部分缺陷  
增加图形化创建表、修改表  
对象列表支持多选批量处理  
GetDDLUtil调整到com.dbboys.db.DDLRepository  

### 20260205
修复组连接管理操作环境变量自动更新问题

### 20260203
getDDL增加对全局临时表的支持；  
getDDL增加表、视图、序列、同义词等的数据库模式支持；  
getDDL优化部分写法；  
增加CHANGELOG.md;  
修复组连接数据库管理操作无法ssh登录问题；

### 20260202
修复sysmaster部分表在列表中未显示缺陷

### 20260201
优化对象列表tab UI  
增加支持group连接  
优化首次打开sql脚本卡顿问题  

### 20260131
修复20260124打包缺少升级程序缺陷  
修复ddl表结构varchar长度为0的缺陷  
提交编译脚本及更新readme  
提交.gitignore

### 20260124
修复获取ddl部分缺陷，增加sqlmode  
修复连接中断后关闭软件卡顿问题  

### 20260118
修复左侧连接树更新后右侧连接没同步问题  
修复编辑、复制会产生两个连接问题  

### 20260117
修复修改默认库为sysmaster之外的库，巡检和容量管理异常  

### 20260115
首次发布  
