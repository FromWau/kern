const mode=process.argv[2]; const fs=require('fs'); const line='x'.repeat(99)+'\n';
const t=Date.now();
if(mode==='log'){ for(let i=0;i<3000;i++) console.log(line.trimEnd()); }
if(mode==='sync'){ for(let i=0;i<3000;i++){ try{fs.writeSync(1,line)}catch(e){fs.writeSync(2,'sync threw '+e.code+' at '+i+'\n');break} } }
fs.writeSync(2,mode+' main done after '+(Date.now()-t)+' ms\n');
if(process.argv[3]==='exit') process.exit(0);
