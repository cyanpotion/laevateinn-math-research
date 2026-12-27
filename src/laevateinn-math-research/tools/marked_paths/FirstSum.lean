import RestorePositions
import Extras
import ProductCount

/- V3C20–25. Count the same ordered pair either by marking an S and
   looking back, or by picking two positions before filling in the word. -/
namespace FirstSum
open D05 Coeff ChoosePositions RestorePositions Extras ProductCount

private theorem mem_all (s k : Nat) (x : Cuts) :
    x ∈ chosen s k ↔ x.1 ++ true :: (x.2.1 ++ false :: x.2.2) ∈ words (s+k) k := by
  by_cases h : 0 < s ∧ 0 < k
  · exact mem_chosen s k h.1 h.2 x
  simp [chosen, h, mem_fixed, List.count_append]
  omega

private theorem nodup_all (s k : Nat) : (chosen s k).Nodup := by
  by_cases h : 0 < s ∧ 0 < k
  · exact nodup_chosen s k h.1 h.2
  simp [chosen, h]

/-- Disjointness across words follows by rejoining a triple. The argument
    preserves the two distinguished positions as well as the underlying word. -/
theorem extras_perm (s k : Nat) :
    ((words (s+k) k).flatMap extras).Perm (chosen s k) := by
  have hd : ((words (s+k) k).flatMap extras).Nodup := by
    rw [List.Nodup, List.pairwise_flatMap]
    refine ⟨fun w _ => nodup_extras w, List.Pairwise.imp ?_ (nodup_words (s+k) k)⟩
    rintro w v hn x hx y hy rfl
    exact hn (((mem_extras w x).mp hx).symm.trans ((mem_extras v x).mp hy))
  apply (List.perm_ext_iff_of_nodup hd (nodup_all s k)).mpr
  intro x
  simp [List.mem_flatMap, mem_extras, mem_all]

theorem colored_perm (s k : Nat) :
    (((words (s+k) k).flatMap extras).map color).Perm (objects s k) :=
  (extras_perm s k).map color

/-- Each mark contributes its unit weight once per starting color.
    Its remaining weight counts choices of a strictly earlier red D. -/
private theorem group_weights (s k : Nat) (hk : 0 < k) (ws : List Word)
    (h : ∀ w ∈ ws, w.count false = s ∧ w.count true = k) :
    (ws.map weight).sum = 2*s*ws.length + (ws.flatMap extras).length := by
  induction ws with
  | nil => simp
  | cons w ws ih =>
    obtain ⟨hs, hd⟩ := h w (.head _)
    rw [List.map_cons, List.sum_cons, weight_extras w (hd.symm ▸ hk), hs,
      ih (fun v hv => h v (.tail _ hv)), List.length_cons, Nat.mul_succ,
      List.flatMap_cons, List.length_append]
    omega

theorem fixed_objects (s k : Nat) : fixed s k = base s k + (objects s k).length := by
  by_cases hk : k = 0
  · subst k
    simp [fixed_zero, base, objects, chosen]
  have hp : 0 < k := by omega
  rw [fixed, group_weights s k hp _ (fun w => (mem_fixed w s k).mp), length_words,
    base, ite_eq_right hk, ← (colored_perm s k).length_eq, List.length_map]

/-- The product of two binomial coefficients counts only positive s and k. -/
theorem fixed_product (s k : Nat) (hs : 0 < s) (hk : 0 < k) :
    fixed s k = 2*s*binom (s+k) k + binom (s+k) 2 * binom (s+k-2) (k-1) := by
  rw [fixed_objects, length_objects s k hs hk, base, ite_eq_right (Nat.ne_of_gt hk)]

theorem object_count (s k : Nat) : (objects s k).length = additional s k := by
  by_cases h : 0 < s ∧ 0 < k
  · apply Nat.mul_left_cancel (by decide : 0 < 2)
    rw [length_objects s k h.1 h.2, twice_product s k h.1 h.2, twice_additional]
  rcases (show s = 0 ∨ k = 0 by omega) with rfl | rfl
  · simp [objects, chosen, (no_singles k).2]
  · simp [objects, chosen, (no_doubles s).2]

theorem boundaries (s k : Nat) : fixed 0 k = 0 ∧ fixed s 0 = s := by
  rw [fixed_objects, object_count, (no_singles k).1, (no_singles k).2, fixed_zero]
  exact ⟨rfl, rfl⟩

theorem twice_positive (s k : Nat) (hk : 0 < k) :
    2 * fixed s k = (4+k)*s*binom (s+k) k := by
  rw [fixed_objects, object_count, Nat.mul_add, twice_additional, base,
    ite_eq_right (Nat.ne_of_gt hk), Nat.add_mul, Nat.add_mul, Nat.mul_comm k s,
    ← Nat.mul_assoc, ← Nat.mul_assoc]

theorem fixed_positive (s k : Nat) (hk : 0 < k) :
    (fixed s k : Rat) = (binom (s+k) k : Rat) * s * (2 + (k : Rat)/2) := by
  have h := congrArg (fun x : Nat => (x : Rat)) (twice_positive s k hk)
  simp only [Rat.natCast_mul, Rat.natCast_add, Rat.natCast_ofNat] at h
  calc
    (fixed s k : Rat) = (fixed s k : Rat) * 2 / 2 := (Rat.mul_div_cancel (by decide)).symm
    _ = _ := by
      rw [Rat.mul_comm _ 2, h, Rat.mul_comm _ (binom (s+k) k : Rat),
        Rat.mul_comm (4 + (k : Rat)), ← Rat.mul_assoc, Rat.div_def, Rat.mul_assoc,
        Rat.add_mul, ← Rat.div_def, ← Rat.div_def]
      have four : (4 : Rat) = 2 * 2 := Rat.natCast_mul 2 2
      rw [four, Rat.mul_div_cancel (by decide)]

/-- The all-unit word gives n separately. No reversal or inversion mean
    enters this derivation. The sum includes k = n/2 when n is even. -/
theorem firstFiniteSumProof (n : Nat) :
    (total n : Rat) = (n : Rat) + ((List.range' 1 (n/2)).map (fun k =>
      (binom (n-k) k : Rat) * ((n-2*k : Nat) : Rat) * (2 + (k : Rat)/2))).sum := by
  rw [by_length, Rat.natCast_add]
  apply congrArg ((n : Rat) + ·)
  suffices ∀ ks : List Nat, (∀ k ∈ ks, 0 < k ∧ 2*k ≤ n) →
      (((ks.map (fun k => fixed (n-2*k) k)).sum : Nat) : Rat) =
      (ks.map (fun k => (binom (n-k) k : Rat) * ((n-2*k : Nat) : Rat) * (2 + (k : Rat)/2))).sum by
    apply this
    intro k hk
    have := List.mem_range'.mp hk
    omega
  intro ks h
  induction ks with
  | nil => rfl
  | cons k ks ih =>
    obtain ⟨hk, hn⟩ := h k (.head _)
    rw [List.map_cons, List.sum_cons, Rat.natCast_add, fixed_positive _ _ hk,
      show n-2*k+k = n-k by omega, ih (fun j hj => h j (.tail _ hj)), List.map_cons, List.sum_cons]

end FirstSum

#print axioms FirstSum.extras_perm
#print axioms FirstSum.colored_perm
#print axioms FirstSum.fixed_objects
#print axioms FirstSum.fixed_product
#print axioms FirstSum.object_count
#print axioms FirstSum.boundaries
#print axioms FirstSum.twice_positive
#print axioms FirstSum.fixed_positive
#print axioms FirstSum.firstFiniteSumProof
