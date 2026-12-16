/* ============================================================
 * LoadRunner VuGen 脚本 —— student-practice-ai-evaluation-system 压测
 * 协议：Web - HTTP/HTML
 * 脚本名：spa_pressure
 * 已实测：登录取 token -> 带 token 查 /api/training/page 返回 200
 *
 * 使用前必做（VuGen 菜单 Tools -> Parameters...）：
 *   参数 usr  : 类型 File，填学生账号，每行一个（stu01 ~ stu10 即可）
 *   说明     : 项目是单设备登录，10/50 个 Vuser 必须用不同账号，
 *              否则互相踢下线，Action 会大量 401。
 *
 * HTTPS 证书：mkcert 本地证书不受信任。二选一：
 *   A. Runtime Settings -> Preferences -> 勾选忽略 SSL 证书错误
 *   B. 把所有 https://localhost 换成 http://127.0.0.1:8080（直连后端，绕过证书）
 * ============================================================ */

/* ---------- vuser_init：每个 Vuser 用独立账号登录，取 token ---------- */
vuser_init()
{
    /* 捕获登录响应体，用于从中截出 token
       响应形如 {"code":200,"msg":"ok","data":{"token":"eyJ...","expiresIn":...}} */
    web_reg_save_param("login_resp",
        "LB/RE=", "RB=", "Search=Body", "IgnoreRedirections=No", LAST);

    web_custom_request("login",
        "URL=https://localhost/api/auth/login",
        "Method=POST",
        "Resource=0",
        "ContentType=application/json",
        "EncType=application/json",
        "Body={\"username\":\"{usr}\",\"password\":\"123456\"}",
        LAST);

    /* 从 login_resp 里截 "token":" 后面的值，存成参数 {token} */
    {
        char *p = strstr(lr_eval_string("{login_resp}"), "\"token\":\"");
        char tok[2048];
        int i = 0;
        if (p) {
            p += 10;                          /* 跳过 "token":" 共 10 个字符 */
            while (p[i] && p[i] != '"' && i < 2047) { tok[i] = p[i]; i++; }
            tok[i] = '\0';
            lr_save_string(tok, "token");
            lr_output_message("登录成功，账号={usr}，token 前30位=%.30s", tok);
        } else {
            lr_error_message("登录未拿到 token，账号={usr}；检查响应login_resp");
        }
    }
    return 0;
}

/* ---------- Action：循环执行，只读查询，不写库 ---------- */
Action()
{
    /* 检查点：响应体里必须出现 {"code":200，否则事务判失败 */
    web_reg_find("Text={\"code\":200", "Search=Body", "SaveCount=ok_cnt", LAST);

    /* 分页查询实训列表：学生只看已发布，纯读操作
       参数 page/size 固定，keyword/status 不传 */
    web_custom_request("training_page",
        "URL=https://localhost/api/training/page?page=1&size=10",
        "Method=GET",
        "Resource=0",
        "Snapshot=t1.inf",
        LAST);

    if (atoi(lr_eval_string("{ok_cnt}")) > 0)
        lr_output_message("查询成功 code=200");
    else
        lr_error_message("查询失败，未见 code=200（可能 token 失效/被踢下线）");

    return 0;
}

/* ---------- vuser_end：退出登录（可选，不退出也行） ---------- */
vuser_end()
{
    web_custom_request("logout",
        "URL=https://localhost/api/auth/logout",
        "Method=POST",
        "Resource=0",
        LAST);
    return 0;
}
