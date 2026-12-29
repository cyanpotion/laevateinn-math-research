package com.xenoamess.cyan_potion.laevateinn.submission;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/** A reviewable view of the active journal form. Each approved action consumes one snapshot. */
public final class PortalForm {
    private static final ObjectMapper JSON = new ObjectMapper();

    private PortalForm() {
    }

    public record Field(String id, String kind, String label, List<String> options) {
        public Field {
            options = List.copyOf(options);
        }
    }

    public record Page(String origin, String title, String stamp, List<Field> fields) {
        public Page {
            fields = List.copyOf(fields);
        }
    }

    public static Page inspect(PortalBrowser browser) throws IOException {
        var view = browser.evaluate(SCRIPT + "(null)");
        if (!view.isObject() || !browser.origin().toString().equals(view.path("origin").asText())) {
            throw new IOException("请在选定的期刊站点打开投稿表单。");
        }
        return JSON.treeToValue(view, Page.class);
    }

    public static void perform(PortalBrowser browser, Page expected, String id, String value, Path file)
            throws IOException {
        if (expected == null || !browser.origin().toString().equals(expected.origin()) || value == null) {
            throw new IOException("请重新核对投稿页面和操作内容。");
        }
        Field field = expected.fields().stream().filter(f -> f.id().equals(id)).findFirst()
                .orElseThrow(() -> new IOException("找不到核对过的投稿控件。"));
        boolean valid = switch (field.kind()) {
            case "text" -> true;
            case "select" -> field.options().contains(value);
            case "check" -> value.equals("true") || value.equals("false");
            case "click", "upload" -> value.isEmpty();
            default -> false;
        };
        boolean upload = field.kind().equals("upload");
        if (!valid || upload != (file != null)) {
            throw new IOException("操作内容与核对过的投稿控件不匹配。");
        }
        // Arguments are JSON data only. No caller-provided selector, property name, path or code.
        String expression = SCRIPT + "(" + JSON.writeValueAsString(List.of(expected, id, value)) + ")";
        if (upload) {
            browser.attachChecked(expression, file);
        } else if (!browser.evaluate(expression).asBoolean(false)) {
            throw new IOException("投稿页面或控件已变化，或控件不接受该操作。请重新核对。");
        }
    }

    // Runs in PortalBrowser's isolated world. Only the public view leaves the browser. DOM references,
    // navigation state and form targets stay here, including any private query parameters.
    private static final String SCRIPT = """
            (request => {
              const key = Symbol.for('laevateinn.portal.form');
              const credentials = /password|passwd|passcode|pwd|captcha|username|userid|account|login|logout|signin|signout|onetime|verificationcode|securitycode|otp|2fa|mfa|apikey|token|secret|cookie|sessionid/i;
              const billing = /creditcard|cardnumber|payment|ccnumber|cccode|cccvv|cccsc|ccexp/i;
              const privateField = /密码|口令|登录|登出|账号|帐号|账户|用户名|验证码|校验码|动态码|安全码|令牌|密钥|支付|信用卡/;
              function sensitive(text) {
                const s = (text || '').normalize('NFKC').replace(/[\\s._-]/g, '');
                return credentials.test(s) || billing.test(s) || privateField.test(s) || /^user$/i.test(s);
              }
              const clean = text => {
                const s = (text || '').replace(/\\s+/g, ' ').trim();
                if (sensitive(s) || /@|:\\/\\/|\\?\\S|&\\S*=|bearer\\s|welcome\\b|signed in|欢迎|\\p{Cf}|\\p{Cc}/iu.test(s))
                  return '';
                return s;
              };
              const visible = e => !e.closest('[hidden],[inert],[aria-hidden="true"]') &&
                  e.checkVisibility({opacityProperty:true, visibilityProperty:true, contentVisibilityAuto:true});
              // Never use a container's innerText. A wrapping label can also contain a textarea,
              // a full list of options, invisible hints, or unrelated markup.
              function caption(e) {
                if (!visible(e)) return '';
                let text = '';
                for (const n of e.childNodes) {
                  if (n.nodeType === Node.TEXT_NODE) text += n.data;
                  else if (n.nodeType === Node.ELEMENT_NODE &&
                      n.matches('span,b,strong,i,em,small,u,sup,sub,abbr,mark')) text += caption(n);
                }
                return text;
              }
              function label(e) {
                if (e.matches('button,a')) return caption(e).trim() || e.getAttribute('aria-label');
                if (e.matches('input[type=submit],input[type=button]'))
                  return e.getAttribute('value') || e.getAttribute('aria-label') || (e.type === 'submit' ? '提交' : '');
                const labels = Array.from(e.labels || [], caption).join(' ').trim();
                const named = (e.getAttribute('aria-labelledby') || '').split(/\\s+/)
                    .map(id => document.getElementById(id))
                    .filter(n => n?.matches('label,span,legend,strong,b')).map(caption).join(' ').trim();
                return labels || e.getAttribute('aria-label') || named || e.placeholder || e.title || '';
              }
              function kind(e) {
                if (e.matches('button:not([type=reset]),a,input[type=submit],input[type=button]')) return 'click';
                if (e.matches('select:not([multiple])')) return 'select';
                if (e.matches('input[type=checkbox],input[type=radio]')) return 'check';
                if (e.matches('input[type=file]:not([webkitdirectory])')) return 'upload';
                if (!e.readOnly && (e.matches('textarea') || (e.matches('input') &&
                    ['text','email','url','tel','number','search','date'].includes(e.type)))) return 'text';
                return '';
              }
              function local(url, target) {
                if (target && target.toLowerCase() !== '_self') return false;
                try {
                  const u = new URL(url, document.baseURI);
                  return u.origin === location.origin && !u.username && !u.password && /^https?:$/.test(u.protocol);
                } catch { return false; }
              }

              const fields = [], refs = [], controls = [], bindings = [], forms = new Set();
              const elements = document.querySelectorAll('input,textarea,select,button,a[href]');
              const loginForms = new Set(), candidates = [];
              for (const e of elements) {
                if (e.type === 'hidden') continue;
                const type = kind(e), raw = label(e);
                if (e.type === 'password' || [e.name,e.id,e.autocomplete,e.placeholder,
                    e.getAttribute('aria-label'),raw].some(sensitive)) {
                  if (e.form && type !== 'click') loginForms.add(e.form);
                  continue;
                }
                if (!type || !visible(e) || e.matches(':disabled') || e.closest('[aria-disabled="true"]')) continue;
                const text = clean(raw);
                if (text) candidates.push({e, type, text});
              }
              const baseTarget = document.querySelector('base[target]')?.target;
              for (const {e, type, text} of candidates) {
                const form = e.form;
                if (loginForms.has(form) && (type === 'click' || e.type === 'email')) continue;
                const target = e.getAttribute('formtarget') ?? form?.getAttribute('target') ?? baseTarget;
                const action = e.getAttribute('formaction') ?? form?.getAttribute('action');
                if (form && !local(action || location.href, target)) continue;
                if (e.matches('a') && (!local(e.href, e.target || baseTarget) || e.hasAttribute('download') ||
                    !/submit|submission|manuscript|new article|start|continue|next|upload|投稿|投递|新稿|继续|下一步|上传/i.test(text)))
                  continue;

                const choices = type === 'select' ? Array.from(e.options).filter(o =>
                    !o.matches(':disabled') && !o.closest('[hidden],[aria-hidden="true"]') &&
                    getComputedStyle(o).display !== 'none' && clean(o.label)) : [];
                const options = choices.map(o => clean(o.label));
                if (type === 'select' && (!options.length || new Set(options).size !== options.length)) continue;
                fields.push({id:'f' + (fields.length + 1), kind:type, label:text, options});
                controls.push({e, choices});
                if (form) forms.add(form);
                refs.push(e, form);
                for (const o of choices) refs.push(o);
                // Scripted edits need not fire input/change. Keep comparisons in this isolated world.
                if (type === 'text' && form && !loginForms.has(form) && !['email','tel'].includes(e.type)
                    && !/email|e-mail|phone|邮箱|邮件|电话/i.test([e.name,e.id,e.autocomplete,text].join(' ')))
                  refs.push(e.value);
                bindings.push([e.type, e.name, e.id, e.href, action, target, form?.getAttribute('method'),
                    form?.getAttribute('enctype'), e.getAttribute('formenctype'),
                    form?.hasAttribute('novalidate'), e.hasAttribute('formnovalidate'),
                    e.getAttribute('formmethod'), e.getAttribute('onclick'), e.accept, choices.map(o => o.value),
                    type === 'check' || type === 'click' ? e.getAttribute('value') : null,
                    type === 'select' ? e.selectedIndex : type === 'check' ? e.checked : null]);
              }
              // A journal can retarget the same controls to another manuscript without an input event.
              // Bind hidden controls by identity and observe their attributes without reading their values.
              const hidden = [];
              for (const e of elements) {
                // Custom upload widgets can replace a hidden FileList without firing input/change.
                if (e.matches('input[type=file]') && (!e.form || forms.has(e.form))) {
                  refs.push(e, e.form, e.name, e.matches(':disabled'));
                  for (const file of e.files) refs.push(file);
                }
                if (e.type !== 'hidden' || !forms.has(e.form)) continue;
                refs.push(e, e.form);
                hidden.push(e);
              }
              const title = clean(document.title);
              const signature = JSON.stringify([location.href, document.baseURI, document.title, fields, bindings]);
              if (!globalThis[key]) {
                const state = globalThis[key] = {};
                state.invalidate = () => {
                  state.observer.disconnect();
                  state.active = null;
                };
                state.observer = new MutationObserver(state.invalidate);
                for (const name of ['input','change','reset','pagehide','popstate'])
                  addEventListener(name, state.invalidate, true);
              }
              const state = globalThis[key];
              const old = state.active;
              if (!old || old.signature !== signature || old.refs.length !== refs.length ||
                  refs.some((node, i) => node !== old.refs[i])) {
                state.invalidate();
                for (const input of hidden)
                  state.observer.observe(input, {attributes:true, attributeFilter:['value','type','name','form','disabled']});
                state.active = {signature, refs, stamp:crypto.randomUUID()};
              }
              const view = {origin:location.origin, title, stamp:state.active.stamp, fields};
              if (!request) return view;
              const [expected, id, value] = request;
              if (JSON.stringify(view) !== JSON.stringify(expected)) return null;
              const index = fields.findIndex(f => f.id === id);
              if (index < 0) return null;
              const {e, choices} = controls[index];
              const field = fields[index];

              // Validate and dispatch in one execution, invalidating the approval before page code runs.
              state.invalidate();
              switch (field.kind) {
                case 'upload': return e;
                case 'click': e.click(); return true;
                case 'check': {
                  const checked = value === 'true';
                  if (e.checked !== checked) {
                    if (e.type === 'radio' && !checked) return false;
                    e.click();
                  }
                  return e.checked === checked;
                }
                case 'select': {
                  const option = choices[field.options.indexOf(value)];
                  if (!option) return false;
                  e.selectedIndex = option.index;
                  break;
                }
                case 'text': {
                  const probe = e.cloneNode(false);
                  probe.value = value;
                  if (probe.value !== value.replace(/\\r\\n?/g, '\\n')) return false;
                  e.value = value;
                  break;
                }
                default: return false;
              }
              e.dispatchEvent(new Event('input', {bubbles:true, composed:true}));
              e.dispatchEvent(new Event('change', {bubbles:true}));
              return true;
            })
            """;
}
