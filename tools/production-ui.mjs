// Serve the browser from an independent HTTPS origin, separate from the relay.
import {createSealedUI} from './sealed-ui.mjs';

const ui=createSealedUI({hosted:true,production:true});
process.once('SIGTERM',()=>ui.close());
ui.listen(19447,'127.0.0.1');
