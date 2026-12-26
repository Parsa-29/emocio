import test from 'node:test';
import assert from 'node:assert/strict';
import {browserArgs} from './sealed-browser.mjs';

test('browser pins exactly two lab keys, using a dedicated temporary profile and only a local URL',()=>{
  const pins=[Buffer.alloc(32,1).toString('base64'),Buffer.alloc(32,2).toString('base64')];
  const args=browserArgs(pins,'/tmp/lab');
  assert.equal(args.at(-1),'https://127.0.0.1:19444/');
  assert(args.includes('--ignore-certificate-errors-spki-list='+pins.join(',')));
  assert(args.includes('--user-data-dir=/tmp/lab'));
  assert(!args.includes('--ignore-certificate-errors'));
  assert.throws(()=>browserArgs([pins[0],pins[0]],'/tmp/lab'));
  assert.throws(()=>browserArgs([pins[0],'invalid'], '/tmp/lab'));
});
