#!/bin/bash
# Every number of the README's tables, one run after another. usage: runall.sh <python> [part]
cd "$(dirname "$0")"; P=${1:-python3}
case "${2:-all}" in
  options|all) $P bench.py options lite,row_test,grouped,not_stored,no_window,per_day,split 1,4 3 ;;&
  european|all) $P bench.py monte_carlo eu_lite,eu_as_table,eu_unguarded,eu_shared,eu_hand,eu_blocks 1,4 5 ;;&
  asian|all) $P bench.py monte_carlo as_lite,as_as_table,as_shared,as_no_window,as_lists,as_hand,as_blocks 1,4 2 ;;&
  puts|all) $P bench.py trees put_lite,put_list,put_2x2,put_10x10,put_10x10_join,put_10x5_once 1,4 2 ;;&
  swaptions|all) $P bench.py trees swaption_lite,swaption_layers_once,swaption_2x1,swaption_5x4,swaption_8x5,swaption_10x5 1,4 1 ;;&
  swaps|all) $P bench.py swaps lite,by_day,hand 1,4 3; $P bench.py swaps deltas_lite,deltas_hand 1,4 2 ;;&
  scenarios|all) $P bench.py swaps scenarios_lite,scenarios_1,scenarios_10,scenarios_30 1,4 1; $P bench.py swaps whole_10,whole_30 1,4 2 ;;&
  slices|all) $P slices.py 4 ;;
esac
