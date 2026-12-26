import { FormEvent, useEffect, useRef, useState } from 'react';
import { Bot, ChevronDown, ChevronRight, RefreshCw, Send, ShieldCheck, Sparkles, User } from 'lucide-react';
import { api } from '../api';
import type { SupportAskResponse } from '../types';
import { Button } from './ui/Button';
import { Spinner } from './ui/Spinner';

interface SupportChatPanelProps { accessToken: string; orderId: string | null; }
interface ChatMessage {
  id: string; role: 'user' | 'assistant'; text: string;
  response?: SupportAskResponse; error?: boolean; retryPrompt?: string;
}
const SUGGESTED = ['Where is my order?','Why is my order late?','Where is my rider?','When will it arrive?'];

export function SupportChatPanel({ accessToken, orderId }: SupportChatPanelProps) {
  const [messages, setMessages] = useState<ChatMessage[]>([]);
  const [input, setInput]       = useState('');
  const [busy, setBusy]         = useState(false);
  const [rateRemaining, setRateRemaining] = useState<number | null>(null);
  const [expandedTools, setExpandedTools] = useState<Record<string,boolean>>({});
  const bottomRef = useRef<HTMLDivElement | null>(null);

  useEffect(() => { bottomRef.current?.scrollIntoView({ behavior:'smooth' }); }, [messages, busy]);

  const sendQuestion = async (question: string) => {
    const trimmed = question.trim();
    if (!trimmed || busy) return;
    setMessages(p => [...p, { id:`u-${Date.now()}`, role:'user', text:trimmed }]);
    setInput('');
    setBusy(true);
    try {
      const res = await api.askSupport(accessToken, trimmed, orderId);
      setRateRemaining(res.rateLimitRemaining);
      setMessages(p => [...p, { id:`a-${Date.now()}`, role:'assistant', text:res.reply, response:res }]);
    } catch (err) {
      setMessages(p => [...p, { id:`e-${Date.now()}`, role:'assistant', text: err instanceof Error ? err.message : 'Unable to reach support.', error:true, retryPrompt:trimmed }]);
    } finally { setBusy(false); }
  };

  return (
    <div className="card flex flex-col theme-transition" style={{ overflow:'hidden' }}>
      {/* Header */}
      <div className="flex items-center justify-between gap-3 border-b border-[--border-soft] px-5 py-4 bg-gradient-to-r from-[--bg-surface-2] to-[--bg-surface] theme-transition">
        <div className="flex items-center gap-3">
          <div className="flex h-9 w-9 items-center justify-center rounded-[10px] bg-[#E8472A]">
            <Bot className="text-white" style={{ height:16, width:16 }} />
          </div>
          <div>
            <h3 className="text-sm font-semibold text-[--text-primary]">Order Support</h3>
            <p className="text-[11px] text-[--text-muted]">
              {orderId ? `Order ${orderId.slice(0,12)}…` : 'Select an order for precise answers'}
              {rateRemaining != null && <span className="font-[family-name:var(--font-mono)] ml-1 tabular-nums">· {rateRemaining}/min</span>}
            </p>
          </div>
        </div>
        <span className="inline-flex items-center gap-1.5 text-[11px] text-[#16A34A] font-medium">
          <ShieldCheck className="h-3.5 w-3.5" /> Verified data
        </span>
      </div>

      {/* Quick prompts */}
      {messages.length === 0 && (
        <div className="flex flex-wrap gap-2 border-b border-[--border-soft] bg-[--bg-surface-2] px-5 py-3 theme-transition">
          {SUGGESTED.map(q => (
            <button key={q} type="button" disabled={busy}
              onClick={() => void sendQuestion(q)}
              className="rounded-full border border-[--border-medium] bg-[--bg-surface] px-3 py-1.5 text-xs font-medium text-[--text-secondary] hover:border-[#E8472A] hover:text-[#E8472A] transition-colors disabled:opacity-40 cursor-pointer theme-transition"
            >{q}</button>
          ))}
        </div>
      )}

      {/* Messages */}
      <div className="flex-1 min-h-0 max-h-96 overflow-y-auto p-5 space-y-4">
        {messages.length === 0 && (
          <div className="text-center py-8 animate-fade-in">
            <Sparkles className="mx-auto mb-3 text-[--border-medium]" style={{ height:32, width:32 }} />
            <p className="text-sm text-[--text-muted]">Ask about your order, rider, ETA, or delay.</p>
          </div>
        )}
        {messages.map(msg => {
          const isUser = msg.role === 'user';
          const isExpanded = Boolean(expandedTools[msg.id]);
          return (
            <div key={msg.id} className={`flex gap-3 animate-fade-in ${isUser ? 'flex-row-reverse' : ''}`}>
              <div className={`shrink-0 flex h-7 w-7 items-center justify-center rounded-full text-white text-xs ${isUser ? 'bg-[--text-primary]' : msg.error ? 'bg-[#DC2626]' : 'bg-[#E8472A]'}`}>
                {isUser ? <User style={{ height:14, width:14 }} /> : <Bot style={{ height:14, width:14 }} />}
              </div>
              <div className={`max-w-[82%] rounded-[12px] px-4 py-3 text-sm theme-transition ${
                isUser ? 'bg-[--text-primary] text-[--bg-canvas] rounded-tr-[4px]'
                : msg.error ? 'bg-[#FEE2E2] border border-[#FECACA] text-[#991B1B] rounded-tl-[4px]'
                : 'bg-[--bg-surface-2] border border-[--border-soft] text-[--text-primary] rounded-tl-[4px]'
              }`}>
                <p className="whitespace-pre-wrap leading-relaxed">{msg.text}</p>
                {msg.error && msg.retryPrompt && (
                  <button onClick={() => void sendQuestion(msg.retryPrompt!)}
                    className="mt-2 inline-flex items-center gap-1 text-xs font-semibold text-[#DC2626] underline cursor-pointer">
                    <RefreshCw className="h-3 w-3" /> Retry
                  </button>
                )}
                {msg.response && (
                  <div className="mt-3 border-t border-[--border-soft] pt-2.5 space-y-1.5">
                    <div className="flex flex-wrap items-center justify-between gap-2 text-[11px] text-[--text-muted]">
                      <span>{msg.response.llmGenerated ? <span className="font-medium text-[--text-secondary]">{msg.response.provider}</span> : 'Deterministic fallback'}
                        {msg.response.delayCategory && <span className="ml-1.5 font-[family-name:var(--font-mono)] font-semibold text-[#D97706]">· {msg.response.delayCategory}</span>}
                      </span>
                      {msg.response.toolCalls.length > 0 && (
                        <button onClick={() => setExpandedTools(p => ({ ...p, [msg.id]: !p[msg.id] }))}
                          className="inline-flex items-center gap-1 font-semibold text-[--text-secondary] hover:text-[#E8472A] cursor-pointer">
                          {isExpanded ? <ChevronDown className="h-3 w-3" /> : <ChevronRight className="h-3 w-3" />}
                          {msg.response.toolCalls.length} tool check{msg.response.toolCalls.length !== 1 && 's'}
                        </button>
                      )}
                    </div>
                    {isExpanded && msg.response.toolCalls.map((tc,i) => (
                      <div key={i} className="rounded-[8px] border border-[--border-soft] bg-[--bg-surface] p-3 theme-transition">
                        <p className="font-[family-name:var(--font-mono)] text-[11px] font-semibold text-[#E8472A]">{tc.toolName}</p>
                        <pre className="mt-1.5 max-h-36 overflow-auto font-[family-name:var(--font-mono)] text-[10px] text-[--text-muted] leading-relaxed">
                          {JSON.stringify(tc.result, null, 2)}
                        </pre>
                      </div>
                    ))}
                  </div>
                )}
              </div>
            </div>
          );
        })}
        {busy && (
          <div className="flex gap-3 animate-fade-in">
            <div className="flex h-7 w-7 items-center justify-center rounded-full bg-[#E8472A]"><Bot style={{ height:14, width:14 }} className="text-white" /></div>
            <div className="flex items-center gap-2 rounded-[12px] rounded-tl-[4px] border border-[--border-soft] bg-[--bg-surface-2] px-4 py-3 theme-transition">
              <Spinner size="xs" />
              <span className="text-xs text-[--text-muted]">Checking live order data…</span>
            </div>
          </div>
        )}
        <div ref={bottomRef} />
      </div>

      {/* Input */}
      <form onSubmit={(e: FormEvent) => { e.preventDefault(); void sendQuestion(input); }}
        className="flex gap-2 border-t border-[--border-soft] p-4 bg-[--bg-surface] theme-transition">
        <input value={input} onChange={e => setInput(e.target.value)} maxLength={500}
          placeholder="Ask about your order, rider, ETA, or delay…"
          className="flex-1 rounded-[9px] border border-[--border-medium] bg-[--bg-surface-2] px-4 py-2.5 text-sm text-[--text-primary] placeholder:text-[--text-faint] outline-none focus:border-[--text-primary] focus:bg-[--bg-surface] transition-colors theme-transition"
        />
        <Button type="submit" variant="primary" size="md" disabled={busy || !input.trim()} loading={busy}
          aria-label="Send" iconLeft={!busy ? <Send className="h-3.5 w-3.5" /> : undefined}>Ask</Button>
      </form>
    </div>
  );
}
