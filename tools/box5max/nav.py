import runpy,sys
runpy.run_module('ui' if sys.argv[1]=='UI' else 'ops',run_name='__main__')
