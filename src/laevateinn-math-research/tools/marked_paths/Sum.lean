/- D05, v003/main.tex line 161. S = false, D = true.
   The parameter n counts letters, not the physical length of a path. -/
namespace D05

/-- Pascal's triangle, with entries above the diagonal zero. -/
def binom : Nat → Nat → Nat
  | _, 0 => 1
  | 0, _+1 => 0
  | n+1, k+1 => binom n (k+1) + binom n k

/-- All length-n words with k double steps, split by their first letter. -/
def words : Nat → Nat → List (List Bool)
  | 0, 0 => [[]]
  | 0, _+1 => []
  | n+1, 0 => (words n 0).map (List.cons false)
  | n+1, k+1 =>
      (words n (k+1)).map (List.cons false) ++ (words n k).map (List.cons true)

theorem length_words (n k : Nat) : (words n k).length = binom n k := by
  induction n generalizing k with
  | zero => cases k <;> rfl
  | succ n ih => cases k <;> simp [words, ih, binom]

theorem mem_words (w : List Bool) (n k : Nat) :
    w ∈ words n k ↔ w.length = n ∧ w.count true = k := by
  induction n generalizing w k with
  | zero => cases k <;> cases w <;> simp [words]
  | succ n ih =>
    cases w with
    | nil => cases k <;> simp [words]
    | cons b w => cases k <;> cases b <;> simp [words, ih]

theorem counts (w : List Bool) : w.count false + w.count true = w.length := by
  induction w with
  | nil => rfl
  | cons b w ih =>
    cases b <;> simp <;> omega

theorem mem_fixed (w : List Bool) (s k : Nat) :
    w ∈ words (s+k) k ↔ w.count false = s ∧ w.count true = k := by
  rw [mem_words, ← counts]
  omega

private theorem map_unique {f : List Bool → List Bool} (hf : Function.Injective f)
    {ws : List (List Bool)} (hd : ws.Nodup) : (ws.map f).Nodup := by
  exact List.pairwise_map.mpr (List.Pairwise.imp (fun h e => h (hf e)) hd)

private theorem cons_unique (b : Bool) {ws : List (List Bool)} (hd : ws.Nodup) :
    (ws.map (List.cons b)).Nodup := by
  exact map_unique (fun _ _ e => (List.cons.inj e).2) hd

theorem nodup_words (n k : Nat) : (words n k).Nodup := by
  induction n generalizing k with
  | zero => cases k <;> simp [words]
  | succ n ih =>
    cases k with
    | zero => exact cons_unique false (ih 0)
    | succ k =>
      rw [words, List.nodup_append]
      refine ⟨cons_unique false (ih _), cons_unique true (ih _), ?_⟩
      intro x hx y hy
      obtain ⟨u, _, rfl⟩ := List.mem_map.mp hx
      obtain ⟨v, _, rfl⟩ := List.mem_map.mp hy
      simp

/-- Each initial D contributes one inversion with every S in the suffix. -/
def inversions : List Bool → Nat
  | [] => 0
  | false :: w => inversions w
  | true :: w => inversions w + w.count false

theorem inversions_snoc (w : List Bool) (b : Bool) :
    inversions (w ++ [b]) = inversions w + if b then 0 else w.count true := by
  induction w with
  | nil => cases b <;> simp [inversions]
  | cons a w ih =>
    cases a <;> cases b <;> simp [inversions, ih, List.count_append] <;> omega

theorem reverse_pair (w : List Bool) :
    inversions w + inversions w.reverse = w.count false * w.count true := by
  induction w with
  | nil => rfl
  | cons b w ih =>
    cases b <;>
      simp [inversions, List.reverse_cons, inversions_snoc, Nat.succ_mul, Nat.mul_succ] <;>
      omega

theorem reverse_perm (n k : Nat) : ((words n k).map List.reverse).Perm (words n k) := by
  apply (List.perm_ext_iff_of_nodup
    (map_unique (fun _ _ e => List.reverse_inj.mp e) (nodup_words n k))
    (nodup_words n k)).mpr
  intro w
  constructor
  · intro h
    obtain ⟨u, hu, rfl⟩ := List.mem_map.mp h
    simpa [mem_words] using hu
  · intro h
    refine List.mem_map.mpr ⟨w.reverse, ?_, List.reverse_reverse _⟩
    simpa [mem_words] using h

private theorem sum_perm {xs ys : List Nat} (h : xs.Perm ys) : xs.sum = ys.sum := by
  induction h with
  | nil => rfl
  | cons _ _ ih => simp [ih]
  | swap => simp [Nat.add_left_comm]
  | trans _ _ ih₁ ih₂ => exact ih₁.trans ih₂

private theorem sum_pairs (ws : List (List Bool)) (s k : Nat)
    (h : ∀ w ∈ ws, w.count false = s ∧ w.count true = k) :
    (ws.map inversions).sum + ((ws.map List.reverse).map inversions).sum =
      s * k * ws.length := by
  induction ws with
  | nil => simp
  | cons w ws ih =>
    have hw := reverse_pair w
    obtain ⟨hs, hk⟩ := h w (by simp)
    rw [hs, hk] at hw
    have ht := ih (fun u hu => h u (List.mem_cons_of_mem _ hu))
    simp only [List.map_cons, List.sum_cons, List.length_cons, Nat.mul_succ]
    omega

/-- Twice the sum over all words, including the empty and one-letter-type cases. -/
theorem twice_sum (s k : Nat) :
    2 * ((words (s+k) k).map inversions).sum = s * k * binom (s+k) k := by
  have h := sum_pairs (words (s+k) k) s k (fun w => (mem_fixed w s k).mp)
  rw [sum_perm ((reverse_perm (s+k) k).map inversions), length_words] at h
  rw [Nat.two_mul]
  exact h

theorem sum_inversions (s k : Nat) :
    ((words (s+k) k).map inversions).sum = s * k * binom (s+k) k / 2 := by
  rw [← twice_sum, Nat.mul_div_cancel_left _ (by decide)]

theorem binom_pos (s k : Nat) : 0 < binom (s+k) k := by
  induction k with
  | zero => simp [binom]
  | succ k ih =>
    rw [Nat.add_succ, binom]
    exact Nat.add_pos_right _ ih

private theorem cancel_mean (t p b : Rat) (hb : b ≠ 0)
    (h : 2 * t = p * b) : t / b = p / 2 := by
  calc
    t / b = (t / b * 2) / 2 := (Rat.mul_div_cancel (by decide)).symm
    _ = (2 * t / b) / 2 := by
      rw [Rat.mul_comm _ 2, Rat.div_def t b, ← Rat.mul_assoc, ← Rat.div_def]
    _ = p / 2 := by rw [h, Rat.mul_div_cancel hb]

/-- Uniform mean, as a rational number even if s and k are both odd. -/
theorem mean_inversions (s k : Nat) :
    (((words (s+k) k).map inversions).sum : Rat) / (words (s+k) k).length =
      (s : Rat) * k / 2 := by
  rw [length_words]
  apply cancel_mean
  · exact Rat.ne_of_gt (Rat.natCast_pos.mpr (binom_pos s k))
  · have h := congrArg (fun x : Nat => (x : Rat)) (twice_sum s k)
    simpa only [Rat.natCast_mul, Rat.natCast_ofNat] using h

end D05

#print axioms D05.nodup_words
#print axioms D05.mem_fixed
#print axioms D05.reverse_pair
#print axioms D05.reverse_perm
#print axioms D05.length_words
#print axioms D05.twice_sum
#print axioms D05.sum_inversions
#print axioms D05.mean_inversions
