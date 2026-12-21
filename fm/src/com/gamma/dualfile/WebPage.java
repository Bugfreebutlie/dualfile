package com.gamma.dualfile;

import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 目录页：一份内联的 HTML + CSS + JS，不依赖任何前端库。
 *
 * 模板就是主线 Python 版里的那一份（assets/page.html），所以两边的网页端
 * 长得一样、按钮一样、行为一样；只有 @@SHARE@@（分享地址）和 @@MAXUP@@
 * 这种跟平台有关的占位符由各自的服务器填。
 */
final class WebPage {

    static final class Entry {
        final String name;
        final boolean dir;
        final long size;
        final long mtime;

        Entry(String name, boolean dir, long size, long mtime) {
            this.name = name;
            this.dir = dir;
            this.size = size;
            this.mtime = mtime;
        }
    }

    private static volatile String TPL_ZH;
    private static volatile String TPL_EN;
    private static volatile String LANG = "zh";

    private WebPage() {
    }

    /** 中英文两份页面模板（就是主线两个仓库里那两份，占位符完全一样）。 */
    static void setTemplates(String zh, String en) {
        TPL_ZH = zh;
        TPL_EN = en;
    }

    static void setLang(String lang) {
        LANG = "en".equals(lang) ? "en" : "zh";
    }

    static String lang() {
        return LANG;
    }

    static String template() {
        return "en".equals(LANG) ? TPL_EN : TPL_ZH;
    }

    static boolean ready() {
        return TPL_ZH != null && TPL_ZH.length() > 0;
    }

    /** 页面上的字：跟模板同一种语言，不然中文壳子配英文按钮很怪。 */
    private static final class Txt {
        final String crumbRoot;
        final String notInserted;
        final String selTitle;
        final String dlTipDir;
        final String dlTipFile;
        final String copy;
        final String copyTip;
        final String move;
        final String moveTip;
        final String download;
        final String rename;
        final String delete;
        final String unreadable;
        final String shareTitle;
        final String shareSub;
        final String shareHint;
        final String noNet;
        final String addrTip;

        Txt(String crumbRoot, String notInserted, String selTitle, String dlTipDir,
            String dlTipFile, String copy, String copyTip, String move, String moveTip,
            String download, String rename, String delete, String unreadable,
            String shareTitle, String shareSub, String shareHint, String noNet,
            String addrTip) {
            this.crumbRoot = crumbRoot;
            this.notInserted = notInserted;
            this.selTitle = selTitle;
            this.dlTipDir = dlTipDir;
            this.dlTipFile = dlTipFile;
            this.copy = copy;
            this.copyTip = copyTip;
            this.move = move;
            this.moveTip = moveTip;
            this.download = download;
            this.rename = rename;
            this.delete = delete;
            this.unreadable = unreadable;
            this.shareTitle = shareTitle;
            this.shareSub = shareSub;
            this.shareHint = shareHint;
            this.noNet = noNet;
            this.addrTip = addrTip;
        }
    }

    private static final Txt ZH = new Txt("根目录", " (未插入)", "勾上这一项", "打包成 zip 下载",
            "下载文件", "复制", "复制，然后到目标文件夹点「📋 粘贴」", "移动",
            "移动（剪切），然后到目标文件夹点「📋 粘贴」", "⬇ 下载", "重命名", "删除",
            "读不了这个文件夹——回 App 里点一下「授权访问全部文件」再试。",
            "📡 分享地址", "（点地址即复制，发给别人即可访问）",
            "手机和访问设备要在同一个 Wi-Fi；这里只有明文 <b>http://</b>，不弹证书提示，首次打开就能用。",
            "(未检测到网络)", "点击复制");

    private static final Txt EN = new Txt("WebRoot", " (not inserted)", "Select this one",
            "Download as zip", "Download file", "Copy",
            "Copy, then open the target folder and click Paste", "Move",
            "Move (cut), then open the target folder and click Paste", "⬇ Download",
            "Rename", "Delete",
            "Can't read this folder — go back to the app and grant all-files access.",
            "📡 Share address", "(click to copy; send it to anyone to let them in)",
            "Both devices must be on the same Wi-Fi; plain <b>http://</b> only — no certificate prompt, it just works.",
            "(no network detected)", "Click to copy");

    private static Txt t() {
        return "en".equals(LANG) ? EN : ZH;
    }

    /** 文件夹读不了时那句提示（WebServer 用）。 */
    static String unreadable() {
        return t().unreadable;
    }

    /** 日志/错误这种一小句：中文在前、英文在后。 */
    static String m(String zh, String en) {
        return "en".equals(LANG) ? en : zh;
    }

    static String esc(String s) {
        if (s == null) {
            return "";
        }
        StringBuilder b = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '&': b.append("&amp;"); break;
                case '<': b.append("&lt;"); break;
                case '>': b.append("&gt;"); break;
                case '"': b.append("&quot;"); break;
                case '\'': b.append("&#x27;"); break;
                default: b.append(c);
            }
        }
        return b.toString();
    }

    /** 放进 JS 单引号字符串里的安全形式（路径里可能真有引号）。 */
    static String jsq(String s) {
        if (s == null) {
            return "";
        }
        StringBuilder b = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' || c == '\'') {
                b.append('\\').append(c);
            } else if (c == '\n' || c == '\r') {
                b.append(' ');
            } else if (c == '<') {
                b.append("\\x3c");
            } else {
                b.append(c);
            }
        }
        return b.toString();
    }

    /**
     * 路径的百分号编码，保留 "/" —— 和 Python 的 urllib.parse.quote 默认行为一致。
     * 页面里的 data-p / href 存的都是这个形式，服务端会再解一次，所以这里是双编码。
     */
    static String urlPath(String s) {
        return percent(s, true);
    }

    /** 完整编码（参数值），空格用 %20，别用 +。 */
    static String url(String s) {
        return percent(s, false);
    }

    private static String percent(String s, boolean keepSlash) {
        if (s == null) {
            return "";
        }
        byte[] data;
        try {
            data = s.getBytes("UTF-8");
        } catch (UnsupportedEncodingException e) {
            return "";
        }
        StringBuilder b = new StringBuilder(data.length * 3);
        for (byte raw : data) {
            int c = raw & 0xff;
            boolean plain = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '-' || c == '_' || c == '.'
                    || c == '~' || (keepSlash && c == '/');
            if (plain) {
                b.append((char) c);
            } else {
                b.append('%');
                b.append(Character.toUpperCase(Character.forDigit((c >> 4) & 0xf, 16)));
                b.append(Character.toUpperCase(Character.forDigit(c & 0xf, 16)));
            }
        }
        return b.toString();
    }

    /** 与 Python 的 urllib.parse.unquote 一致：只认 %XX，"+" 保持原样。 */
    static String unquote(String s) {
        if (s == null || s.indexOf('%') < 0) {
            return s == null ? "" : s;
        }
        byte[] out = new byte[s.length()];
        int n = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '%' && i + 2 < s.length()) {
                int hi = Character.digit(s.charAt(i + 1), 16);
                int lo = Character.digit(s.charAt(i + 2), 16);
                if (hi >= 0 && lo >= 0) {
                    out[n++] = (byte) ((hi << 4) | lo);
                    i += 2;
                    continue;
                }
            }
            byte[] one = String.valueOf(c).getBytes(StandardCharsetsHolder.UTF8);
            for (byte x : one) {
                if (n >= out.length) {
                    byte[] bigger = new byte[out.length * 2 + 8];
                    System.arraycopy(out, 0, bigger, 0, n);
                    out = bigger;
                }
                out[n++] = x;
            }
        }
        try {
            return new String(out, 0, n, "UTF-8");
        } catch (UnsupportedEncodingException e) {
            return s;
        }
    }

    private static final class StandardCharsetsHolder {
        static final java.nio.charset.Charset UTF8 = java.nio.charset.Charset.forName("UTF-8");
    }

    /** Python: "%.0f%s" / 空间：B K M G T。 */
    static String human(long n) {
        double v = n;
        String[] u = {"B", "K", "M", "G", "T"};
        for (int i = 0; i < u.length; i++) {
            if (v < 1024) {
                return String.format(Locale.US, "%.0f", v) + u[i];
            }
            v = v / 1024.0;
        }
        return String.format(Locale.US, "%.1f", v) + "T";
    }

    /** Python: time.strftime("%m-%d %H:%M")。 */
    static String time(long ms) {
        return new SimpleDateFormat("MM-dd HH:mm", Locale.US).format(new Date(ms));
    }

    /** 目录页 HTML：占位符和 Python 的 render_index 一一对应。 */
    static String index(String rootKey, List<WebRoot> roots, String rel,
                        List<Entry> entries, String msg, String maxUp,
                        List<String> addrs) {
        String tpl = template();
        if (tpl == null) {
            throw new IllegalStateException("页面模板还没加载 / page template not loaded");
        }
        Txt tx = t();

        StringBuilder rootsHtml = new StringBuilder();
        for (WebRoot r : roots) {
            String label = r.label;
            if (!r.dir.isDirectory()) {
                label = label + tx.notInserted;
            }
            rootsHtml.append("<a class=\"root").append(r.key.equals(rootKey) ? " active" : "")
                    .append("\" href=\"/?root=").append(r.key).append("&p=\">")
                    .append(esc(label)).append("</a>");
        }

        String[] parts = rel.split("/");
        StringBuilder crumbs = new StringBuilder("<a href=\"/?root=" + rootKey + "&p=\">"
                + esc(tx.crumbRoot) + "</a>");
        StringBuilder acc = new StringBuilder();
        for (String part : parts) {
            if (part.length() == 0) {
                continue;
            }
            acc.append('/').append(part);
            String a = acc.toString();
            while (a.startsWith("/")) {
                a = a.substring(1);
            }
            crumbs.append("<span class=\"sep\">/</span><a href=\"/?root=").append(rootKey)
                    .append("&p=").append(urlPath(a)).append("\">").append(esc(part)).append("</a>");
        }

        StringBuilder rows = new StringBuilder();
        if (rel.length() > 0) {
            int cut = rel.lastIndexOf('/');
            String up = cut < 0 ? "" : rel.substring(0, cut);
            rows.append("<tr class=\"up\"><td class=\"s\"></td><td><a href=\"/?root=")
                    .append(rootKey).append("&p=").append(urlPath(up))
                    .append("\">📁 ..</a></td><td></td><td></td><td></td></tr>");
        }
        for (Entry e : entries) {
            String q = urlPath(e.name);
            String full = rel.length() == 0 ? e.name : rel + "/" + e.name;
            while (full.startsWith("/")) {
                full = full.substring(1);
            }
            String qfull = urlPath(full);
            String icon;
            String link;
            String sizeS;
            if (e.dir) {
                icon = "📁";
                link = "/?root=" + rootKey + "&p=" + qfull;
                sizeS = "—";
            } else {
                icon = "📄";
                link = "/dl?root=" + rootKey + "&p=" + qfull;
                sizeS = human(e.size);
            }
            String jsfull = esc(qfull).replace("'", "\\'");
            String dl = "/dl?root=" + rootKey + "&p=" + qfull;
            String dltip = e.dir ? tx.dlTipDir : tx.dlTipFile;

            rows.append("<tr data-p=\"").append(qfull)
                    .append("\" data-n=\"").append(qfull)
                    .append("\" data-s=\"").append(e.dir ? 0 : e.size)
                    .append("\" data-t=\"").append(e.mtime / 1000)
                    .append("\" data-d=\"").append(e.dir ? 1 : 0).append("\">")
                    .append("<td class=\"s\"><input type=\"checkbox\" class=\"ck\" title=\"")
                    .append(esc(tx.selTitle)).append("\" onclick=\"pick(this)\"></td>")
                    .append("<td><span class=\"ico\">").append(icon).append("</span><a href=\"")
                    .append(link).append("\">").append(esc(e.name)).append("</a></td>")
                    .append("<td class=\"size\">").append(sizeS)
                    .append("</td><td class=\"date\">").append(e.dir ? "" : time(e.mtime))
                    .append("</td>")
                    .append("<td class=\"ops\">")
                    .append("<button class=\"opc\" onclick=\"clipSel('copy','").append(jsfull)
                    .append("')\" title=\"").append(esc(tx.copyTip)).append("\">")
                    .append(esc(tx.copy)).append("</button>")
                    .append("<button class=\"opc\" onclick=\"clipSel('move','").append(jsfull)
                    .append("')\" title=\"").append(esc(tx.moveTip)).append("\">")
                    .append(esc(tx.move)).append("</button>")
                    .append("<a class=\"btn\" href=\"").append(dl).append("\" title=\"")
                    .append(dltip).append("\">").append(esc(tx.download)).append("</a>")
                    .append("<button onclick=\"rn('").append(jsfull).append("')\">")
                    .append(esc(tx.rename)).append("</button> ")
                    .append("<button class=\"del\" onclick=\"del_('").append(jsfull)
                    .append("')\">").append(esc(tx.delete)).append("</button></td></tr>");
        }

        String msgHtml = msg == null || msg.length() == 0 ? ""
                : "<div class=\"msg\">" + esc(msg) + "</div>";

        StringBuilder addrHtml = new StringBuilder();
        if (addrs != null) {
            for (String a : addrs) {
                addrHtml.append("<span class=\"addr\" title=\"").append(esc(tx.addrTip))
                        .append("\" onclick=\"cp(this)\">http://")
                        .append(a).append(":8080/</span>");
            }
        }
        if (addrHtml.length() == 0) {
            addrHtml.append("<span class='hint'>").append(esc(tx.noNet)).append("</span>");
        }
        String share = "<div class=\"share\"><b>" + esc(tx.shareTitle) + "</b>" + esc(tx.shareSub)
                + "<br>" + addrHtml
                + "<div class=\"hint\">" + tx.shareHint + "</div>"
                + "<div class=\"bfmqr-line\"><a class=\"addr\" href=\"#\" onclick=\"bfmQrOpen();return false\">"
                + m("📱 扫码连接", "📱 Scan to connect") + "</a></div></div>";
        return inject(tpl.replace("@@ROOTS@@", rootsHtml.toString())
                .replace("@@ROOTS2@@", rootsHtml.toString())
                .replace("@@CRUMBS@@", crumbs.toString())
                .replace("@@MSG@@", msgHtml)
                .replace("@@ROWS@@", rows.toString())
                .replace("@@MAXUP@@", maxUp)
                .replace("@@SHARE@@", share)
                .replace("@@ROOTJS@@", jsonString(rootKey))
                .replace("@@PATHJS@@", jsonString(rel)));
    }

    /**
     * 模板保持和主线一模一样（tools/check-pages.py 会比对），但主机端多一条能力：
     * 明文 http 页面拿不到浏览器 Wake Lock，开关在页面上只是「受限」。
     * 这里补一段脚本，把开关改发到 /awake，由手机自己拿 CPU / Wi-Fi 锁顶上。
     * 再加一个「扫码连接」弹层：图由主机端 /qr.png 现画，另一台设备扫一下就能打开。
     */
    private static String inject(String html) {
        boolean en = "en".equals(LANG);
        String patch = (en ? AWAKE_EN : AWAKE_ZH) + QR_CSS + (en ? QR_EN : QR_ZH) + DESK_CSS;
        int i = html.lastIndexOf("</body>");
        if (i < 0) {
            i = html.lastIndexOf("</html>");
        }
        if (i < 0) {
            return html + patch;
        }
        return html.substring(0, i) + patch + html.substring(i);
    }

    /**
     * 横着拿就看电脑版：手机那套卡片样式是给竖屏一列塞下的，掌机 / 手机横过来时
     * 一屏只能看到四五个文件。这里不换视口（换了会整页缩小或横向滚动），只把
     * 卡片布局改回表格：一行一个文件，操作还在最右边。
     */
    private static final String DESK_CSS = String.join("\n",
            "<style>/* bfm-desk-view：横屏一行一个文件 */",
            "@media (max-width:760px) and (orientation:landscape) and (max-height:560px){",
            " body{font-size:14px}",
            " main{display:flex;flex-direction:column;margin:10px auto 20px;padding:0 12px}",
            " main>*{flex:0 0 auto}",
            " main>table{display:table;width:100%;background:#fff;box-shadow:0 1px 3px #0001;border-radius:8px}",
            " main>table thead{display:table-header-group}",
            " main>table tbody{display:table-row-group}",
            " main>table tr{display:table-row;background:transparent;border:0;border-radius:0;padding:0;margin:0}",
            " main>table td{display:table-cell;border:0;border-bottom:1px solid #eef0f3;padding:7px 10px;",
            "  font-size:13px;line-height:1.35;word-break:normal;margin:0}",
            " main>table td.size,main>table td.date{display:table-cell;font-size:12.5px;color:#777;margin:0;",
            "  white-space:nowrap}",
            " main>table td.ops{display:table-cell;text-align:right;white-space:nowrap;margin:0}",
            " main>table td.ops button,main>table td.ops a.btn{display:inline-block;min-height:0;padding:3px 8px;",
            "  margin:0 0 0 4px;font-size:12px;line-height:18px;border-radius:4px}",
            " #mbar{display:none}",
            " .upbtns{display:contents}",
            " header{position:static;padding:8px 12px}",
            " .bar{margin:8px 0;gap:6px}",
            " .bar input,.bar button{padding:6px 10px;font-size:13px;min-height:0;border-radius:6px}",
            " #sq{font-size:13.5px;padding:6px 10px}",
            " .share{order:9;display:flex;align-items:center;flex-wrap:wrap;gap:8px;",
            "  padding:8px 12px;margin:14px 0 0}",
            " .share br,.share b,.share .hint{display:none}",
            " .share .bfmqr-line{margin:0}",
            "}",
            "html.dark main>table{background:#1a212a}",
            "</style>");

    /** 扫码弹层：样式两份语言共用，文案各一份。图片来自主机端 /qr.png。 */
    private static final String QR_CSS = String.join("\n",
            "<style>/* bfm-qr-host */",
            "#bfmqr{position:fixed;inset:0;z-index:120;background:rgba(10,16,24,.58);display:none;",
            " overflow:auto;-webkit-overflow-scrolling:touch;padding:12px}",
            "#bfmqr.on{display:block}",
            "#bfmqr .card{background:#fff;color:#222;border-radius:14px;padding:14px 14px 10px;",
            " max-width:320px;margin:2.5vh auto 12px;text-align:center;box-shadow:0 12px 44px #0006}",
            "#bfmqr .t{font-weight:600;font-size:15px;margin-bottom:8px}",
            "#bfmqr img{display:block;width:auto;height:auto;max-width:100%;max-height:34vh;margin:0 auto;",
            " border-radius:6px;image-rendering:pixelated}",
            "#bfmqr .u{font:12px/1.4 ui-monospace,SFMono-Regular,Consolas,monospace;color:#3a7bd5;",
            " word-break:break-all;margin-top:8px}",
            "#bfmqr .h{font-size:12px;line-height:1.45;color:#5a6a7a;margin-top:4px}",
            "#bfmqr button{margin-top:10px;padding:8px 20px;font-size:14px;border:1px solid #ccd2da;",
            " border-radius:9px;background:#eef2f6;cursor:pointer}",
            "html.dark #bfmqr .card{background:#1a212a;color:#dfe6ee}",
            "html.dark #bfmqr .u{color:#a8cdf0}",
            "html.dark #bfmqr .h{color:#8b9aab}",
            "html.dark #bfmqr button{background:#232c37;border-color:#33404e;color:#dfe6ee}",
            ".share .bfmqr-line{margin-top:8px}",
            "</style>");

    private static final String QR_ZH = String.join("\n",
            "<div id=\"bfmqr\" role=\"dialog\" aria-modal=\"true\" aria-label=\"扫码连接\">",
            " <div class=\"card\">",
            "  <div class=\"t\">扫码打开</div>",
            "  <img id=\"bfmqr-img\" alt=\"二维码\">",
            "  <div class=\"u\" id=\"bfmqr-url\"></div>",
            "  <div class=\"h\">同一 Wi-Fi 下用手机或平板扫这个码，直接打开当前地址；扫不开就手输上面的地址。</div>",
            "  <button type=\"button\" onclick=\"bfmQrClose()\">关闭</button>",
            " </div>",
            "</div>",
            "<script>/* bfm-qr-host：二维码由主机端画，另一台设备扫一下就能连 */",
            "(function(){",
            " var box=document.getElementById('bfmqr'),img=document.getElementById('bfmqr-img'),",
            "     u=document.getElementById('bfmqr-url');",
            " if(!box||!img)return;",
            " window.bfmQrOpen=function(){",
            "  var url=location.origin?location.origin+'/':(location.protocol+'//'+location.host+'/');",
            "  img.src='/qr.png?u='+encodeURIComponent(url);",
            "  u.textContent=url;",
            "  box.classList.add('on');",
            " };",
            " window.bfmQrClose=function(){box.classList.remove('on')};",
            " box.addEventListener('click',function(e){if(e.target===box)window.bfmQrClose()});",
            " document.addEventListener('keydown',function(e){if(e.key==='Escape')window.bfmQrClose()});",
            "})();",
            "</script>");

    private static final String QR_EN = String.join("\n",
            "<div id=\"bfmqr\" role=\"dialog\" aria-modal=\"true\" aria-label=\"Scan to connect\">",
            " <div class=\"card\">",
            "  <div class=\"t\">Scan to open</div>",
            "  <img id=\"bfmqr-img\" alt=\"QR code\">",
            "  <div class=\"u\" id=\"bfmqr-url\"></div>",
            "  <div class=\"h\">Scan this with a phone or tablet on the same Wi-Fi to open this address; if it will not scan, type the address above.</div>",
            "  <button type=\"button\" onclick=\"bfmQrClose()\">Close</button>",
            " </div>",
            "</div>",
            "<script>/* bfm-qr-host: the host draws the code, another device scans it */",
            "(function(){",
            " var box=document.getElementById('bfmqr'),img=document.getElementById('bfmqr-img'),",
            "     u=document.getElementById('bfmqr-url');",
            " if(!box||!img)return;",
            " window.bfmQrOpen=function(){",
            "  var url=location.origin?location.origin+'/':(location.protocol+'//'+location.host+'/');",
            "  img.src='/qr.png?u='+encodeURIComponent(url);",
            "  u.textContent=url;",
            "  box.classList.add('on');",
            " };",
            " window.bfmQrClose=function(){box.classList.remove('on')};",
            " box.addEventListener('click',function(e){if(e.target===box)window.bfmQrClose()});",
            " document.addEventListener('keydown',function(e){if(e.key==='Escape')window.bfmQrClose()});",
            "})();",
            "</script>");

    private static final String AWAKE_ZH = String.join("\n",
            "<script>/* bfm-awake-host：开关落到手机（主机端） */",
            "(function(){",
            " if(typeof awakeHold!=='function'||typeof AW==='undefined'||!AW)return;",
            " var origHold=awakeHold,hostOn=false;",
            " function api(q){return fetch('/awake?'+q,{cache:'no-store'}).then(function(r){",
            "  return r.json().then(function(j){",
            "   if(!r.ok||!j||!j.ok)throw new Error((j&&j.error)||('HTTP '+r.status));",
            "   return j})})}",
            " renderAwake=function(){",
            "  var b=document.getElementById('wk');if(!b)return;",
            "  var h=AW.on&&AW.why==='host';",
            "  b.textContent=AW.on?(h?'☕ 防休眠：开（主机端）':(AW.lock?'☕ 防休眠：开':'☕ 防休眠：开（受限）')):'☕ 防休眠：关';",
            "  b.classList.remove('on');b.classList.remove('onwarn');",
            "  if(AW.on)b.classList.add(AW.lock?'on':'onwarn');",
            "  b.title=!AW.on",
            "   ?'不让手机（主机端）和这台设备空闲休眠；10 分钟没有上传或文件操作会自动关掉'",
            "   :(h?'手机已经在防休眠：CPU 不睡、Wi-Fi 不掉，关掉屏幕服务也照跑；10 分钟没有上传或文件操作会自动关（这台设备要长亮请自己保持屏幕）'",
            "     :(AW.lock?'正在阻止这台设备休眠；10 分钟没有上传或文件操作会自动关掉'",
            "       :'开关是开的，但这个地址浏览器不允许阻止休眠（http 明文页面的限制）；换成 https 地址打开才能真正生效'));",
            " };",
            " awakeHold=function(){",
            "  if(!AW.on)return;",
            "  var screen=null,gotScreen=false,wantScreen=!!(navigator.wakeLock&&navigator.wakeLock.request);",
            "  function screenOn(){",
            "   if(!wantScreen||gotScreen)return;",
            "   navigator.wakeLock.request('screen').then(function(l){",
            "    gotScreen=true;screen=l;",
            "    l.addEventListener('release',function(){gotScreen=false;screen=null;",
            "     if(AW.on)setTimeout(awakeHold,600)});",
            "   }).catch(function(){});",
            "  }",
            "  api('on=1').then(function(){",
            "   hostOn=true;",
            "   AW.lock={release:function(){",
            "    var was=hostOn||gotScreen;hostOn=false;",
            "    try{if(screen)screen.release()}catch(e){}",
            "    screen=null;gotScreen=false;",
            "    if(was)api('on=0').catch(function(){});",
            "   }};",
            "   AW.why='host';renderAwake();",
            "   st('防休眠已打开：手机不睡、Wi-Fi 不掉，关屏服务也照跑；这台设备的屏幕也尽量保持常亮（10 分钟没有上传或文件操作会自动关）');",
            "   screenOn();",
            "  }).catch(function(e){",
            "   if(wantScreen){origHold();return}",
            "   AW.lock=null;AW.why='denied';renderAwake();",
            "   st('主机端没能开启防休眠：'+((e&&e.message)||e));",
            "  });",
            "  renderAwake();",
            " };",
            " setInterval(function(){if(AW.on&&AW.why==='host')api('on=1&hb=1').catch(function(){})},60000);",
            " try{",
            "  if(!(navigator.wakeLock&&navigator.wakeLock.request)&&localStorage.getItem(AWKEY)==='1'){",
            "   AW.on=true;AW.last=Date.now();awakeHold();",
            "  }",
            " }catch(e){}",
            "})();",
            "</script>");

    private static final String AWAKE_EN = String.join("\n",
            "<script>/* bfm-awake-host: hand the switch to the phone */",
            "(function(){",
            " if(typeof awakeHold!=='function'||typeof AW==='undefined'||!AW)return;",
            " var origHold=awakeHold,hostOn=false;",
            " function api(q){return fetch('/awake?'+q,{cache:'no-store'}).then(function(r){",
            "  return r.json().then(function(j){",
            "   if(!r.ok||!j||!j.ok)throw new Error((j&&j.error)||('HTTP '+r.status));",
            "   return j})})}",
            " renderAwake=function(){",
            "  var b=document.getElementById('wk');if(!b)return;",
            "  var h=AW.on&&AW.why==='host';",
            "  b.textContent=AW.on?(h?'☕ WebAwake: on (host)':(AW.lock?'☕ WebAwake: on':'☕ WebAwake: on (limited)')):'☕ WebAwake: off';",
            "  b.classList.remove('on');b.classList.remove('onwarn');",
            "  if(AW.on)b.classList.add(AW.lock?'on':'onwarn');",
            "  b.title=!AW.on",
            "   ?'Keep the phone (host) and this device from idle-sleeping; turns itself off after 10 min without uploads or file actions'",
            "   :(h?'The phone stays awake: CPU and Wi-Fi are held up, the server keeps running with the screen off; auto-off after 10 min idle (keep this device screen on yourself if you need it)'",
            "     :(AW.lock?'Keeping this device from sleeping; auto-off after 10 min without uploads or file actions'",
            "       :'The switch is on, but this address is not a secure context, so the browser will not hold a wake lock; use an https address for that'));",
            " };",
            " awakeHold=function(){",
            "  if(!AW.on)return;",
            "  var screen=null,gotScreen=false,wantScreen=!!(navigator.wakeLock&&navigator.wakeLock.request);",
            "  function screenOn(){",
            "   if(!wantScreen||gotScreen)return;",
            "   navigator.wakeLock.request('screen').then(function(l){",
            "    gotScreen=true;screen=l;",
            "    l.addEventListener('release',function(){gotScreen=false;screen=null;",
            "     if(AW.on)setTimeout(awakeHold,600)});",
            "   }).catch(function(){});",
            "  }",
            "  api('on=1').then(function(){",
            "   hostOn=true;",
            "   AW.lock={release:function(){",
            "    var was=hostOn||gotScreen;hostOn=false;",
            "    try{if(screen)screen.release()}catch(e){}",
            "    screen=null;gotScreen=false;",
            "    if(was)api('on=0').catch(function(){});",
            "   }};",
            "   AW.why='host';renderAwake();",
            "   st('WebAwake on: the phone stays up and its Wi-Fi holds, so the server keeps running with the screen off; this device also tries to stay lit (auto-off after 10 min idle)');",
            "   screenOn();",
            "  }).catch(function(e){",
            "   if(wantScreen){origHold();return}",
            "   AW.lock=null;AW.why='denied';renderAwake();",
            "   st('The host could not go awake: '+((e&&e.message)||e));",
            "  });",
            "  renderAwake();",
            " };",
            " setInterval(function(){if(AW.on&&AW.why==='host')api('on=1&hb=1').catch(function(){})},60000);",
            " try{",
            "  if(!(navigator.wakeLock&&navigator.wakeLock.request)&&localStorage.getItem(AWKEY)==='1'){",
            "   AW.on=true;AW.last=Date.now();awakeHold();",
            "  }",
            " }catch(e){}",
            "})();",
            "</script>");

    /** json.dumps 的字符串形式（够用就行：引号、反斜杠、控制字符）。 */
    static String jsonString(String s) {
        if (s == null) {
            return "\"\"";
        }
        StringBuilder b = new StringBuilder(s.length() + 8).append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': b.append("\\\""); break;
                case '\\': b.append("\\\\"); break;
                case '\n': b.append("\\n"); break;
                case '\r': b.append("\\r"); break;
                case '\t': b.append("\\t"); break;
                default:
                    if (c < 0x20) {
                        b.append(String.format(Locale.US, "\\u%04x", (int) c));
                    } else {
                        b.append(c);
                    }
            }
        }
        return b.append('"').toString();
    }

    /** 给 Content-Disposition 的 filename*=UTF-8'' 用。 */
    static String fileName(String s) {
        try {
            return URLEncoder.encode(s == null ? "" : s, "UTF-8").replace("+", "%20");
        } catch (UnsupportedEncodingException e) {
            return "";
        }
    }
}
