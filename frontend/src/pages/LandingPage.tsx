import { useEffect, useState } from 'react';
import { Link } from 'react-router-dom';
import { motion, useReducedMotion } from 'framer-motion';
import { ArrowUpRight } from 'lucide-react';
import { PageMeta } from '../components/seo/PageMeta';
import './editorial.css';

const modes = [
  ['Process with confidence', 'Persist the original operation before contacting the processor.'],
  ['Recover uncertain payments', 'Retrieve the original payment status when the response is lost.'],
  ['Correct additional collections', 'Restore the intended net amount through a corrective refund.'],
];
const money = (p: number) => new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR' }).format(p / 100);
function parseAmount(value: string) {
  if (!/^\d+(\.\d{1,2})?$/.test(value)) return 0;
  const [whole, fraction = ''] = value.split('.');
  const p = Number(whole) * 100 + Number(fraction.padEnd(2, '0'));
  return Number.isSafeInteger(p) && p > 0 && p <= 100000000 ? p : 0;
}
export function LandingPage() {
  const reduced = useReducedMotion();
  const [mode, setMode] = useState(1);
  const [amount, setAmount] = useState('4850.75');
  const [step, setStep] = useState(-1);
  const [running, setRunning] = useState(false);
  const [error, setError] = useState('');
  const p = parseAmount(amount);
  useEffect(() => {
    if (!running) return;
    const timer = window.setTimeout(() => {
      if (step >= 3) { setStep(4); setRunning(false); }
      else setStep(s => s + 1);
    }, reduced ? 50 : 700);
    return () => window.clearTimeout(timer);
  }, [running, step, reduced]);
  const gross = step < 2 ? 0 : mode === 2 && step >= 3 ? 2 * p : p;
  const refund = mode === 2 && step >= 4 ? p : 0;
  const choose = (i: number) => { if (!running) { setMode(i); setStep(-1); setError(''); } };
  const labels = ['Operation identity retained', 'Outbox committed', mode === 1 ? 'Response lost · collection recorded' : 'Processor collection recorded', mode === 2 ? 'Additional collection detected' : 'Authoritative status retrieved', mode === 2 ? 'Corrective refund completed' : 'Outcome reconciled'];
  return <div className="editorial">
    <PageMeta title="PayOnce — Every payment. Moving forward." description="Sandbox payment processing, recovery and independent financial reconciliation." canonicalPath="/" />
    <a className="skip-link" href="#editorial-main">Skip to content</a>
    <header className="ed-nav"><Link className="ed-brand" to="/"><i/>PayOnce</Link><nav aria-label="Primary"><a href="#product">Product</a><a href="#technology">Technology</a><Link to="/developers">Developers</Link><a href="#faq">Resources</a></nav><Link className="ed-light-button" to="/dashboard">Explore sandbox <ArrowUpRight size={16}/></Link></header>
    <main id="editorial-main">
    <section className="ed-hero"><span className="ed-tag">Process. Recover. Reconcile. / Payment infrastructure</span><div className="ed-split"><motion.h1 initial={reduced ? false : {opacity:0,y:20}} animate={{opacity:1,y:0}} transition={{duration:.65}}>Every payment.<br/>Moving forward.</motion.h1><div><p>PayOnce brings durable payment processing, recovery and financial reconciliation together. Resolve uncertain outcomes without losing sight of the original transaction.</p><span className="ed-tag">Developer sandbox · No real money</span></div></div></section>
    <div className="ed-orange ed-wave"><svg viewBox="0 0 1080 240" preserveAspectRatio="xMidYMid slice" aria-hidden="true"><g className="ed-dots">{Array.from({length:1024},(_,k)=>{const i=Math.floor(k/16),j=k%16;return <circle key={k} cx={i*17} cy={j*15+10+Math.sin(i*.11+j*.25)*25} r={.7+Math.abs(Math.sin(i*.17+j*.21))*1.6} fill="#ffcaac" opacity={.2+.5*Math.abs(Math.sin(i*.13+j*.4))}/>})}</g></svg><a className="ed-button" href="#product">Explore PayOnce <ArrowUpRight size={18}/></a></div>
    <section className="ed-section ed-split"><h2>Financial reliability.<br/>Built into every operation.</h2><p>Reported engineering results from the PayOnce financial reliability checkpoint. Sandbox results, not commercial performance claims.</p></section>
    <div className="ed-stats">{[['E6 benchmark','20','Logical orders tested'],['Corrective recovery','10/10','Reported successful refunds'],['Median refund latency','1.022s','Reported sandbox result']].map(([label,value,desc],i)=><div key={label} style={{background:['#a79af1','#e6e9e0','#d7fa51'][i]}}><span className="ed-tag">{label}</span><strong>{value}</strong>{desc}</div>)}</div>
    <section id="product" className="ed-section ed-split"><h2>Turn payment uncertainty<br/>into a resolved outcome.</h2><p>Three connected capabilities, designed around the realities of distributed financial systems.</p></section>
    <div className="ed-mosaic">{['Reliable payment execution.','Resolve lost responses.','Every collection accounted for.'].map((title,i)=><article key={title} style={{background:['#e6e9e0','#cfdff5','#f0c2a8'][i]}}><div><span className="ed-tag">0{i+1} / {['Process','Recover','Reconcile'][i]}</span><h3>{title}</h3></div><div className="ed-paper">{i===0?<><small>Illustrative payment amount</small><strong>{money(785050)}</strong><p>✓ Operation persisted</p><div className="ed-confirm">Processor confirmed</div></>:i===1?<svg viewBox="0 0 240 130" role="img" aria-label="Illustrative recovery progression"><path d="M15 100H225M15 65H225M15 30H225" stroke="#aabbd1"/><motion.path d="M15 100H65V50H120V90H170V25H225" stroke="#6051c4" strokeWidth="2" fill="none" initial={reduced?false:{pathLength:0}} whileInView={{pathLength:1}} viewport={{once:true}} transition={{duration:1.4}}/><text x="15" y="122" fontSize="10">Submit</text><text x="225" y="122" textAnchor="end" fontSize="10">Verified</text></svg>:['Gross','Refund','Net'].map((t,j)=><div className="ed-row" key={t}><span>{t}</span><b>{['₹29,998','−₹14,999','₹14,999'][j]}</b></div>)}</div><a className="ed-button" href="#experiment" onClick={()=>choose(i)}>Explore {['processing','recovery','reconciliation'][i]} <ArrowUpRight size={16}/></a></article>)}</div>
    <section id="technology" className="ed-feature"><div className="ed-routing"><svg viewBox="0 0 420 290" role="img" aria-label="Illustrative operation routing"><g fill="none" stroke="#303b51"><path d="M210 48V90M210 90C210 130 75 110 75 160M210 90V160M210 90C210 130 345 110 345 160M75 195V235H210M345 195V235H210M210 195V235"/></g>{[[150,12,120,'Original operation'],[24,160,102,'Durable outbox'],[159,160,102,'Processor'],[294,160,102,'Status retrieval'],[135,235,150,'Verified outcome']].map(([x,y,w,t])=><g key={t}><rect x={x} y={y} width={w} height="36" fill="#f5f7f0"/><text x={Number(x)+Number(w)/2} y={Number(y)+22} fontSize="11" textAnchor="middle">{t}</text></g>)}{!reduced&&<circle r="4" fill="#f04405"><animateMotion dur="3s" repeatCount="indefinite" path="M210 48V90C210 130 345 110 345 160V195V235H210"/></circle>}</svg><span className="ed-tag">Illustrative operation routing</span></div><div className="ed-feature-copy"><span className="ed-tag">Infrastructure</span><h2>One operation.<br/>A durable identity.</h2><p>PostgreSQL-backed processing and independent processor evidence help recover financial outcomes without blind retries.</p><a className="ed-button" href="#experiment">Inspect the engine <ArrowUpRight size={16}/></a></div></section>
    <section id="experiment" className="ed-section ed-dark ed-feature"><div><span className="ed-tag">Interactive product experience</span><h2>Everything in sync.<br/>Even when a response isn't.</h2><div className="ed-selector">{modes.map(([title,desc],i)=><button key={title} disabled={running} aria-pressed={mode===i} onClick={()=>choose(i)}>{title}{mode===i&&<small>{desc}</small>}</button>)}</div></div><div className="ed-trace"><span className="ed-tag">Illustrative execution trace</span><form onSubmit={e=>{e.preventDefault();if(!p){setError('Enter a valid amount up to ₹10,00,000.');return;}setError('');setStep(-1);setRunning(true);}}><label htmlFor="ed-amount">Amount (INR)</label><div><input id="ed-amount" value={amount} inputMode="decimal" disabled={running} onChange={e=>{setAmount(e.target.value);setStep(-1);setError('');}}/><button disabled={running}>{running?'Running…':'Run experiment →'}</button></div></form><div role="status">{error}{labels.map((t,i)=><div key={i} className="ed-row" style={{opacity:step>=i?1:.65}}><span>{t}</span><b>{step>=i?'✓':'—'}</b></div>)}{[['Gross collected',gross],['Corrective refund',refund],['Net collected',gross-refund]].map(([t,v])=><div className="ed-row" key={t}><span>{t}</span><strong>{step<0?'—':money(Number(v))}</strong></div>)}</div><small>Educational model · Not live processor evidence</small></div></section>
    <section className="ed-feature"><div className="ed-feature-copy"><span className="ed-tag">Merchant operations</span><h2>See the complete financial picture.</h2><p>Track collections, corrective refunds and net financial outcomes in one operational workspace.</p><Link className="ed-button" to="/dashboard">Open merchant workspace <ArrowUpRight size={16}/></Link></div><div className="ed-routing ed-lavender"><div className="ed-paper"><small>Illustrative merchant overview</small><strong>{money(3249425)}</strong><svg viewBox="0 0 300 100" role="img" aria-label="Illustrative chart composition"><path d="M0 80H300M0 40H300" stroke="#deded7"/><path d="M0 80L50 65L100 75L150 35L200 60L250 15L300 30" stroke="#6551c7" strokeWidth="2" fill="none"/></svg><small>Illustrative chart composition</small></div></div></section>
    <section id="faq" className="ed-section ed-feature"><h2>Frequently asked questions.</h2><div>{[['Does PayOnce process real money?','No. PayOnce is a developer sandbox with an independent simulated processor.'],['What happens when a response is lost?','The original operation identity is retained and authoritative status is retrieved before a safe replay is considered.'],['How are duplicate collections handled?','Additional successful collections can create a corrective refund obligation. The accepted original payment is preserved.'],['How can developers integrate?','Use authenticated merchant operations, scoped API keys and checkout tokens.']].map(([q,a])=><details key={q}><summary>{q}</summary><p>{a}</p></details>)}</div></section>
    <section className="ed-section ed-orange ed-split"><h2>Build for what<br/>happens next.</h2><Link className="ed-button" to="/demo">Explore the sandbox <ArrowUpRight size={16}/></Link></section>
    </main><footer className="ed-footer"><div><Link className="ed-brand" to="/"><i/>PayOnce</Link><p>Payment reliability infrastructure.</p><small>Sandbox only.</small></div><div><b>Product</b><Link to="/features">Processing</Link><Link to="/how-it-works">Recovery</Link><Link to="/security">Security</Link></div><div><b>Developers</b><Link to="/docs">Documentation</Link><Link to="/dashboard">Merchant workspace</Link><Link to="/login">Sign in</Link><Link to="/register">Register</Link></div><div><b>Resources</b><Link to="/contact">Contact</Link><Link to="/privacy">Privacy</Link><Link to="/terms">Terms</Link></div></footer>
  </div>;
}
